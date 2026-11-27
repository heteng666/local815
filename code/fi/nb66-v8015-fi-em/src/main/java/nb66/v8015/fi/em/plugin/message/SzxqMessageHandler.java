package nb66.v8015.fi.em.plugin.message;

import com.alibaba.fastjson.JSONObject;
import kd.bos.dataentity.entity.DynamicObject;
import kd.bos.dataentity.entity.DynamicObjectCollection;
import kd.bos.dataentity.utils.StringUtils;
import kd.bos.exception.KDBizException;
import kd.bos.logging.Log;
import kd.bos.logging.LogFactory;
import kd.bos.orm.query.QCP;
import kd.bos.orm.query.QFilter;
import kd.bos.servicehelper.DispatchServiceHelper;
import kd.bos.servicehelper.QueryServiceHelper;
import kd.bos.workflow.engine.msg.AbstractMessageServiceHandler;
import kd.bos.workflow.engine.msg.ctx.MessageContext;
import kd.bos.workflow.engine.msg.info.MessageInfo;
import kd.bos.workflow.engine.msg.info.ToDoInfo;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 功能说明: 集成待办任务到数智湘勤统一待办（数据服务中心 tydbSyncDone）
 *
 * <p>平台形态说明：统一待办对外只提供一个写入接口 tydbSyncDone，属于"流程状态快照全量覆盖"型：
 * 一次调用同时更新 流程状态(flowStatus) + 当前节点集合(currents) + 一条已办(done)。
 * 流程按 appCode + processInstanceId 定位，已办按 appCode + done.sourceTaskId 定位，重复调用只更新不新增。</p>
 *
 * <p>方法映射：
 * <ul>
 *   <li>createToDo  → 推一次快照，currents = 当前未办结节点，done = 该实例最近一条已办（无则构造"发起"岗）</li>
 *   <li>dealToDo    → 推一次快照，currents = 剩余节点，done = 本次办结的岗位</li>
 *   <li>deleteToDo  → 平台无物理删除接口，靠 currents 全量替换使待办消失</li>
 *   <li>sendMessage → 平台本期未提供消息接口，仅记录日志</li>
 * </ul></p>
 *
 * <p>鉴权与加密：SM3 签名换短时令牌、SM4/CBC 报文加解密在 ISCB 集成云方案中配置，
 * 本类只负责组装明文业务 JSON。若现场 ISCB 不支持 SM4，需改为 HttpClient 直连，
 * 并在 invokeSyncDone 中补充 令牌换取 + SM4 加密 + 响应解密 三段逻辑。</p>
 *
 * 变更日志：
 * 1. 初始版本 - 数智湘勤统一待办消息渠道实现（依据《统一待办外部接入接口说明 v1.5》）
 *
 * @author heteng
 * @since 2026/11/20
 */
public class SzxqMessageHandler extends AbstractMessageServiceHandler {

    final Log logger = LogFactory.getLog(SzxqMessageHandler.class);

    /** 流程状态：审批中 */
    private static final int FLOW_RUNNING = 1;
    /** 流程状态：已拒绝 */
    private static final int FLOW_REJECTED = 2;
    /** 流程状态：已结束 */
    private static final int FLOW_FINISHED = 3;
    /** 流程状态：提前停止 */
    private static final int FLOW_STOPPED = 4;
    /** 流程状态：已取消 */
    private static final int FLOW_CANCELED = 5;

    /** 平台要求的时间格式，北京时间 UTC+8，不带时区与毫秒 */
    private static final String TIME_PATTERN = "yyyy-MM-dd HH:mm:ss";

    /** 电脑端地址最大长度 */
    private static final int MAX_DETAIL_URL_LENGTH = 1000;
    /** 移动端路由最大长度 */
    private static final int MAX_MOBILE_ROUTE_LENGTH = 500;
    /** 业务名称最大长度 */
    private static final int MAX_TITLE_LENGTH = 1000;

    /**
     * 工作流任务表：流程实例字段名。
     * 注意：不同苍穹版本字段名可能有差异，上线前按现场表结构核对，
     * 如为 actinstid / processinstanceid 等，只需改这一处。
     */
    private static final String FIELD_PROCESS_INSTANCE_ID = "processinstanceid";
    /**
     * 工作流任务表：受理人字段名。
     * 若现场使用独立的任务分配表（而非 wf_task 上的 assignee），
     * 只需替换 getUserIdsByTask 方法，其余逻辑不受影响。
     */
    private static final String FIELD_ASSIGNEE = "assignee";

    /** ISCB 中注册的接口编码，与第三方路径后缀一致 */
    private static final String ISCB_INTERFACE_CODE = "tydbSyncDone";

    // ==================================================================================
    // 待办推送（创建单据）
    // ==================================================================================
    @Override
    public void createToDo(MessageContext messageContext, ToDoInfo toDoInfo) {
        logger.info("SzxqMessageHandler createToDo messageContext = 【" + messageContext + "】,toDoInfo = 【" + toDoInfo + "】");
        try {
            // done 传 null：由该实例最近一条已办补齐；没有任何已办时构造"发起"岗
            Map<String, Object> body = buildSyncBody(messageContext, toDoInfo, null, null, null, null);
            if (body == null) {
                logger.info("SzxqMessageHandler createToDo 未构建出有效快照，跳过推送,processInstanceId="
                        + messageContext.getProcessInstanceId());
                return;
            }
            invokeSyncDone(body, "createToDo", messageContext.getProcessInstanceId(), messageContext.getTaskId());
            logger.info("SzxqMessageHandler createToDo 推送待办成功,processInstanceId=" + messageContext.getProcessInstanceId());
        } catch (Exception e) {
            logger.error("SzxqMessageHandler createToDo 推送待办时发生异常:" + e.getMessage(), e);
            throw new KDBizException("调用数智湘勤统一待办创建接口失败，请查看调用日志：" + e.getMessage());
        }
    }

    // ==================================================================================
    // 已办推送（关闭单据）
    // ==================================================================================
    @Override
    public void dealToDo(MessageContext messageContext, ToDoInfo toDoInfo) {
        logger.info("SzxqMessageHandler dealToDo messageContext = 【" + messageContext + "】,toDoInfo = 【" + toDoInfo + "】");
        try {
            Long taskId = messageContext.getTaskId();
            String approvalType = mapApprovalType(toDoInfo);
            String comment = getTaskComment(toDoInfo);

            // done 传本次办结的任务ID，currents 由剩余未办结节点组成
            Map<String, Object> body = buildSyncBody(messageContext, toDoInfo, taskId, null, approvalType, comment);
            if (body == null) {
                logger.info("SzxqMessageHandler dealToDo 未构建出有效快照，跳过推送,taskId=" + taskId);
                return;
            }
            invokeSyncDone(body, "dealToDo", messageContext.getProcessInstanceId(), taskId);
            logger.info("SzxqMessageHandler dealToDo 推送已办成功,taskId=" + taskId + ",approvalType=" + approvalType);
        } catch (Exception e) {
            logger.error("SzxqMessageHandler dealToDo 推送已办时发生异常:" + e.getMessage(), e);
            throw new KDBizException("调用数智湘勤统一待办已办接口失败，请查看调用日志：" + e.getMessage());
        }
    }

    // ==================================================================================
    // 删除待办
    // ==================================================================================
    @Override
    public void deleteToDo(MessageContext messageContext, ToDoInfo toDoInfo) {
        String state = toDoInfo.getState() == null ? "" : toDoInfo.getState().name();
        logger.info("SzxqMessageHandler deleteToDo messageContext = 【" + messageContext + "】,toDoInfo = 【" + toDoInfo + "】,state=" + state);
        try {
            // 场景一：待办重算后立即重建。后续 createToDo 的全量快照会覆盖 currents，
            // 此处不调用接口，避免向平台推送一个"空节点"的中间态。
            if ("DELETEANDCREATE".equals(state)) {
                logger.info("SzxqMessageHandler deleteToDo 待办重算场景，交由后续 createToDo 覆盖,processInstanceId="
                        + messageContext.getProcessInstanceId());
                return;
            }

            // 场景二：转交、指派、单人撤回。平台无物理删除接口，
            // 通过重新推送快照（currents 中剔除被删除人）使该审批人的待办消失。
            // done 沿用最近一条已办，sourceTaskId 不变，平台按幂等更新，不会新增已办。
            Set<Long> removedUserIds = new HashSet<>();
            List<Long> userIds = toDoInfo.getUserIds();
            if (userIds != null) {
                removedUserIds.addAll(userIds);
            }
            Map<String, Object> body = buildSyncBody(messageContext, toDoInfo, null, removedUserIds, null, null);
            if (body == null) {
                logger.warn("SzxqMessageHandler deleteToDo 未构建出有效快照，跳过推送,processInstanceId="
                        + messageContext.getProcessInstanceId());
                return;
            }
            invokeSyncDone(body, "deleteToDo", messageContext.getProcessInstanceId(), messageContext.getTaskId());
            logger.info("SzxqMessageHandler deleteToDo 待办移除成功,processInstanceId=" + messageContext.getProcessInstanceId());
        } catch (Exception e) {
            logger.error("SzxqMessageHandler deleteToDo 删除待办时发生异常:" + e.getMessage(), e);
            throw new KDBizException("调用数智湘勤统一待办删除接口失败，请查看调用日志：" + e.getMessage());
        }
    }

    // ==================================================================================
    // 通知推送
    // ==================================================================================
    @Override
    public void sendMessage(MessageContext ctx, MessageInfo message) {
        super.sendMessage(ctx, message);
        // 统一待办本期只开放 tydbSyncDone 一个写入接口，没有独立的消息接口。
        // 此处只记录日志，不发起请求、不抛异常，避免阻塞消息渠道与流程。
        logger.info("SzxqMessageHandler sendMessage 平台未提供消息接口，跳过推送,标题=【"
                + (message == null ? "" : message.getTitle()) + "】");
    }

    // ==================================================================================
    // 快照构建
    // ==================================================================================

    /**
     * 构建统一待办同步报文（加密前的明文 JSON 结构）。
     *
     * @param messageContext 流程上下文
     * @param toDoInfo       待办信息
     * @param doneTaskId     本次要记为已办的任务ID；传 null 表示取该实例最近一条已办
     * @param excludeUserIds 需要从 currents 中剔除的用户（删除待办场景）
     * @param approvalType   已办动作覆盖值；传 null 时按已办记录推断
     * @param comment        审批意见覆盖值；传 null 时传空串
     * @return 报文 Map；若当前无可推送节点且不应推终态，返回 null
     */
    private Map<String, Object> buildSyncBody(MessageContext messageContext, ToDoInfo toDoInfo,
                                              Long doneTaskId, Set<Long> excludeUserIds,
                                              String approvalType, String comment) {
        String appKey = getAppKey();
        if (StringUtils.isBlank(appKey)) {
            throw new KDBizException("未配置数智湘勤 appKey，请检查系统参数 szxqappid");
        }

        Long processInstanceId = messageContext.getProcessInstanceId();
        if (processInstanceId == null) {
            throw new KDBizException("流程实例ID为空，无法推送数智湘勤统一待办");
        }
        String piid = processInstanceId.toString();

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("appCode", appKey);
        body.put("processInstanceId", piid);
        body.put("businessKey", StringUtils.isBlank(messageContext.getBusinessKey())
                ? piid : messageContext.getBusinessKey());

        // 流程定义
        Map<String, String> def = getProcessDefinition(messageContext.getProcessDefinitionId());
        body.put("processDefinitionKey", StringUtils.isBlank(def.get("number")) ? piid : def.get("number"));
        String defName = def.get("name");
        body.put("processDefinitionName", StringUtils.isBlank(defName)
                ? defaultString(messageContext.getEntityName(), piid) : defName);
        // 流程分类名称：统一待办只存外部系统自己的分类，不写入平台流程分类表。
        // 默认按业务实体名称归类；如需按苍穹流程分类归类，改取 wf_processdef 的分类字段。
        String categoryName = messageContext.getEntityName();
        body.put("categoryName", StringUtils.isBlank(categoryName) ? "外部流程" : categoryName);

        // 业务名称
        body.put("rwmc", buildTitle(toDoInfo, piid));

        // 发起人
        String submitUsername = getUserNumber(messageContext.getStartUserId());
        if (StringUtils.isBlank(submitUsername)) {
            throw new KDBizException("发起人登录名为空，无法推送数智湘勤统一待办,processInstanceId=" + piid);
        }
        body.put("submitUsername", submitUsername);
        Date submitTime = getInstanceStartTime(processInstanceId);
        body.put("submitTime", formatTime(submitTime));
        String deptName = getUserDeptName(messageContext.getStartUserId());
        if (StringUtils.isNotBlank(deptName)) {
            body.put("initiatorDept", deptName);
        }

        // 办理地址
        body.put("detailUrl", buildDetailUrl(toDoInfo));
        body.put("mobileRoute", buildMobileRoute(toDoInfo, piid));

        // 当前节点
        List<Map<String, Object>> currents = buildCurrents(processInstanceId, excludeUserIds);
        // 已办
        Map<String, Object> done = buildDone(processInstanceId, doneTaskId, submitUsername, submitTime, approvalType, comment);

        int flowStatus = resolveFlowStatus(currents, done);

        if (flowStatus == FLOW_RUNNING) {
            if (currents.isEmpty()) {
                // 未结束却没有任何待办节点：属于中间态，跳过本次推送，等下一次快照修正
                return null;
            }
            body.put("flowStatus", FLOW_RUNNING);
            body.put("currents", currents);
        } else {
            body.put("flowStatus", flowStatus);
            body.put("currents", new ArrayList<Map<String, Object>>());
            if (flowStatus == FLOW_FINISHED) {
                body.put("finishedWithAgree", Boolean.TRUE);
            }
        }
        body.put("done", done);
        return body;
    }

    /**
     * 构建当前节点集合。平台按 currents 全量替换待办，因此这里必须是该实例当前全部未办结节点。
     * 同一节点多人（会签）时 taskKey 相同，assignees 合并到同一项。
     */
    private List<Map<String, Object>> buildCurrents(Long processInstanceId, Set<Long> excludeUserIds) {
        List<Map<String, Object>> currents = new ArrayList<>();
        DynamicObjectCollection tasks = QueryServiceHelper.query("wf_task",
                "id,name,createdate," + FIELD_ASSIGNEE,
                new QFilter[]{new QFilter(FIELD_PROCESS_INSTANCE_ID, QCP.equals, processInstanceId)});
        if (tasks == null || tasks.isEmpty()) {
            return currents;
        }

        // 先汇总所有任务及其受理人，避免逐条查用户表
        Map<Long, Map<String, Object>> nodeMap = new LinkedHashMap<>();
        Map<Long, List<Long>> nodeUsers = new LinkedHashMap<>();
        Set<Long> allUserIds = new HashSet<>();
        for (DynamicObject task : tasks) {
            Long wfTaskId = task.getLong("id");
            if (wfTaskId == null) {
                continue;
            }
            List<Long> userIds = getUserIdsByTask(task);
            if (excludeUserIds != null && !excludeUserIds.isEmpty()) {
                userIds.removeAll(excludeUserIds);
            }
            if (userIds.isEmpty()) {
                continue;
            }
            Map<String, Object> node = new LinkedHashMap<>();
            node.put("taskKey", wfTaskId.toString());
            node.put("taskName", defaultString(task.getString("name"), "审批"));
            node.put("taskStartTime", formatTime(task.getDate("createdate")));
            nodeMap.putIfAbsent(wfTaskId, node);
            nodeUsers.computeIfAbsent(wfTaskId, k -> new ArrayList<Long>()).addAll(userIds);
            allUserIds.addAll(userIds);
        }

        if (nodeMap.isEmpty()) {
            return currents;
        }

        Map<Long, DynamicObject> users = getUsers(new ArrayList<>(allUserIds));
        for (Map.Entry<Long, Map<String, Object>> entry : nodeMap.entrySet()) {
            List<String> assignees = new ArrayList<>();
            for (Long userId : nodeUsers.get(entry.getKey())) {
                DynamicObject user = users.get(userId);
                String login = user == null ? null : user.getString("number");
                if (StringUtils.isNotBlank(login) && !assignees.contains(login)) {
                    assignees.add(login);
                }
            }
            if (assignees.isEmpty()) {
                // 该节点的人都匹配不到登录名，平台会因"当前节点审批人不能为空"拒绝，跳过该节点
                logger.warn("SzxqMessageHandler buildCurrents 节点无有效登录名，已跳过,taskId=" + entry.getKey());
                continue;
            }
            entry.getValue().put("assignees", assignees);
            currents.add(entry.getValue());
        }
        return currents;
    }

    /**
     * 获取单个待办任务的受理人ID列表。
     * 若现场苍穹使用独立的任务分配表，请替换本方法实现。
     */
    private List<Long> getUserIdsByTask(DynamicObject task) {
        return parseIdList(task == null ? null : task.get(FIELD_ASSIGNEE));
    }

    /**
     * 构建已办记录。
     * 平台要求 done 必填，但流程刚发起时还没有任何已办，此时构造一条"发起"岗，
     * sourceTaskId 固定为 START_{processInstanceId}，保证同一流程重复调用的幂等性。
     */
    private Map<String, Object> buildDone(Long processInstanceId, Long doneTaskId,
                                          String submitUsername, Date submitTime,
                                          String approvalType, String comment) {
        DynamicObject hit = null;
        if (doneTaskId != null) {
            hit = QueryServiceHelper.queryOne("wf_hitaskinst",
                    "id,name,createdate,endtime," + FIELD_ASSIGNEE,
                    new QFilter[]{new QFilter("id", QCP.equals, doneTaskId)});
        }
        if (hit == null) {
            // 取该实例最近一条已办（endtime 最大）
            DynamicObjectCollection hits = QueryServiceHelper.query("wf_hitaskinst",
                    "id,name,createdate,endtime," + FIELD_ASSIGNEE,
                    new QFilter[]{new QFilter(FIELD_PROCESS_INSTANCE_ID, QCP.equals, processInstanceId)});
            if (hits != null) {
                for (DynamicObject h : hits) {
                    if (hit == null || compareTime(h.getDate("endtime"), hit.getDate("endtime")) > 0) {
                        hit = h;
                    }
                }
            }
        }

        Map<String, Object> done = new LinkedHashMap<>();
        if (hit == null) {
            done.put("sourceTaskId", "START_" + processInstanceId);
            done.put("taskKey", "start");
            done.put("taskName", "发起");
            done.put("assignee", submitUsername);
            done.put("approvalType", StringUtils.isBlank(approvalType) ? "agree" : approvalType);
            done.put("taskComment", comment == null ? "" : comment);
            done.put("startTime", formatTime(submitTime));
            done.put("endTime", formatTime(submitTime));
            return done;
        }

        Long wfTaskId = hit.getLong("id");
        Date startTime = hit.getDate("createdate");
        Date endTime = hit.getDate("endtime");
        // 已办只可能有一个办理人，取第一个能匹配到登录名的
        String assignee = getFirstUserNumber(hit.get(FIELD_ASSIGNEE));

        done.put("sourceTaskId", String.valueOf(wfTaskId));
        done.put("taskKey", String.valueOf(wfTaskId));
        done.put("taskName", defaultString(hit.getString("name"), "审批"));
        done.put("assignee", StringUtils.isBlank(assignee) ? submitUsername : assignee);
        done.put("approvalType", StringUtils.isBlank(approvalType) ? "agree" : approvalType);
        done.put("taskComment", comment == null ? "" : comment);
        done.put("startTime", formatTime(startTime));
        done.put("endTime", formatTime(endTime == null ? startTime : endTime));
        return done;
    }

    /**
     * 由剩余节点与已办动作推导流程状态。
     * 平台约束：状态一旦进入 2/3/4/5，不能再改回其他值。
     */
    private int resolveFlowStatus(List<Map<String, Object>> currents, Map<String, Object> done) {
        if (currents != null && !currents.isEmpty()) {
            return FLOW_RUNNING;
        }
        Object actionValue = done == null ? null : done.get("approvalType");
        String action = actionValue == null ? "" : actionValue.toString().toLowerCase(Locale.ROOT);
        if ("refuse".equals(action) || "reject".equals(action) || "multi_refuse".equals(action)
                || "empty_user_auto_reject".equals(action)) {
            return FLOW_REJECTED;
        }
        if ("revoke".equals(action)) {
            return FLOW_CANCELED;
        }
        if ("stop".equals(action) || "terminate".equals(action)) {
            return FLOW_STOPPED;
        }
        return FLOW_FINISHED;
    }

    // ==================================================================================
    // 接口调用
    // ==================================================================================

    /**
     * 调用 ISCB 注册的 tydbSyncDone 接口。
     * SM3 签名、令牌换取、SM4 加解密由 ISCB 集成方案完成，此处只传明文业务 JSON。
     */
    private JSONObject invokeSyncDone(Map<String, Object> body, String action, Long processInstanceId, Long taskId) {
        String requestJson = JSONObject.toJSONString(body);
        logger.info("SzxqMessageHandler invokeSyncDone [" + action + "] piid=" + processInstanceId
                + ",taskId=" + taskId + ",请求参数:" + requestJson);

        String response = DispatchServiceHelper.invokeBizService(
                "isc", "iscb", "IscWebApiService",
                "invoke",
                new Object[]{ISCB_INTERFACE_CODE, body});

        if (StringUtils.isBlank(response)) {
            throw new KDBizException("统一待办同步失败：未收到数智湘勤响应,processInstanceId=" + processInstanceId);
        }
        logger.info("SzxqMessageHandler invokeSyncDone [" + action + "] 响应:" + response);

        JSONObject result;
        try {
            result = JSONObject.parseObject(response);
        } catch (Exception e) {
            // 响应头 X-Sm-Enc 为 SM4 时需先解密；ISCB 未解密时应在此处接入解密逻辑
            throw new KDBizException("统一待办同步失败：响应报文解析异常，请确认是否已解密," + e.getMessage());
        }
        if (result == null) {
            throw new KDBizException("统一待办同步失败：响应报文为空,processInstanceId=" + processInstanceId);
        }

        // 1. 网关层：code 为字符串，"0" 才是成功
        String gatewayCode = result.getString("code");
        if (StringUtils.isNotBlank(gatewayCode) && !"0".equals(gatewayCode)) {
            String msg = result.getString("message");
            logger.error("SzxqMessageHandler invokeSyncDone 网关拒绝,code=" + gatewayCode + ",message=" + msg);
            throw new KDBizException("统一待办同步被网关拒绝：" + gatewayCode + " " + defaultString(msg, "未知错误"));
        }

        // 2. 业务层：以 success 判断，HTTP 200 也可能失败
        Boolean success = result.getBoolean("success");
        if (!Boolean.TRUE.equals(success)) {
            String errorCode = result.getString("errorCode");
            String errorMessage = result.getString("errorMessage");
            logger.error("SzxqMessageHandler invokeSyncDone 业务校验失败,errorCode=" + errorCode
                    + ",errorMessage=" + errorMessage + ",processInstanceId=" + processInstanceId);
            throw new KDBizException("统一待办同步失败：" + defaultString(errorCode, "") + " " + defaultString(errorMessage, "未知错误"));
        }

        // 3. 记录平台侧标识，orderId / doneId 超出 JS 安全整数范围，按字符串处理
        JSONObject data = result.getJSONObject("data");
        if (data != null) {
            logger.info("SzxqMessageHandler invokeSyncDone 受理成功,orderId=" + data.getString("orderId")
                    + ",doneId=" + data.getString("doneId")
                    + ",appCode=" + data.getString("appCode")
                    + ",flowStatus=" + data.getString("flowStatus"));
        }
        return result;
    }

    // ==================================================================================
    // 基础数据查询
    // ==================================================================================

    private String getAppKey() {
        return System.getProperty("szxqappid");
    }

    /**
     * 查询流程定义编号、名称与分类名称。
     * 分类名称取不到时由调用方用 entityName 兜底。
     */
    private Map<String, String> getProcessDefinition(Long processDefinitionId) {
        Map<String, String> map = new HashMap<>();
        if (processDefinitionId == null) {
            return map;
        }
        DynamicObject def = QueryServiceHelper.queryOne("wf_processdef", "number,name",
                new QFilter[]{new QFilter("id", QCP.equals, processDefinitionId)});
        if (def == null) {
            logger.warn("SzxqMessageHandler getProcessDefinition 未找到流程定义,processDefinitionId=" + processDefinitionId);
            return map;
        }
        map.put("number", def.getString("number"));
        map.put("name", def.getString("name"));
        return map;
    }

    /**
     * 流程实例发起时间：取该实例最早创建的任务时间；查不到时用当前时间。
     */
    private Date getInstanceStartTime(Long processInstanceId) {
        DynamicObjectCollection tasks = QueryServiceHelper.query("wf_task", "createdate",
                new QFilter[]{new QFilter(FIELD_PROCESS_INSTANCE_ID, QCP.equals, processInstanceId)});
        Date earliest = null;
        if (tasks != null) {
            for (DynamicObject task : tasks) {
                Date created = task.getDate("createdate");
                if (created != null && (earliest == null || created.before(earliest))) {
                    earliest = created;
                }
            }
        }
        if (earliest != null) {
            return earliest;
        }
        DynamicObjectCollection hits = QueryServiceHelper.query("wf_hitaskinst", "createdate",
                new QFilter[]{new QFilter(FIELD_PROCESS_INSTANCE_ID, QCP.equals, processInstanceId)});
        if (hits != null) {
            for (DynamicObject hit : hits) {
                Date created = hit.getDate("createdate");
                if (created != null && (earliest == null || created.before(earliest))) {
                    earliest = created;
                }
            }
        }
        return earliest == null ? new Date() : earliest;
    }

    /**
     * 批量查询用户，返回 id -> DynamicObject(number/name)
     */
    private Map<Long, DynamicObject> getUsers(List<Long> ids) {
        if (ids == null || ids.isEmpty()) {
            return new HashMap<>();
        }
        DynamicObjectCollection users = QueryServiceHelper.query("bos_user", "id,number,name",
                new QFilter[]{new QFilter("id", QCP.in, ids)});
        Map<Long, DynamicObject> map = new HashMap<>();
        if (users != null) {
            for (DynamicObject user : users) {
                map.put(user.getLong("id"), user);
            }
        }
        return map;
    }

    /**
     * 用户ID -> 登录名（bos_user.number）。平台人员字段一律要求登录名。
     */
    private String getUserNumber(Long userId) {
        if (userId == null) {
            return null;
        }
        DynamicObject user = QueryServiceHelper.queryOne("bos_user", "number",
                new QFilter[]{new QFilter("id", QCP.equals, userId)});
        return user == null ? null : user.getString("number");
    }

    /**
     * 由受理人字段解析出第一个匹配到登录名的用户，用于已办办理人。
     */
    private String getFirstUserNumber(Object assigneeValue) {
        List<Long> ids = parseIdList(assigneeValue);
        if (ids.isEmpty()) {
            return null;
        }
        Map<Long, DynamicObject> users = getUsers(ids);
        for (Long id : ids) {
            DynamicObject user = users.get(id);
            if (user != null && StringUtils.isNotBlank(user.getString("number"))) {
                return user.getString("number");
            }
        }
        return null;
    }

    /**
     * 发起部门名称：bos_user.org -> bos_org.name
     */
    private String getUserDeptName(Long userId) {
        if (userId == null) {
            return null;
        }
        try {
            DynamicObject user = QueryServiceHelper.queryOne("bos_user", "org",
                    new QFilter[]{new QFilter("id", QCP.equals, userId)});
            if (user == null) {
                return null;
            }
            Long orgId = user.getLong("org");
            if (orgId == null || orgId == 0L) {
                return null;
            }
            DynamicObject org = QueryServiceHelper.queryOne("bos_org", "name",
                    new QFilter[]{new QFilter("id", QCP.equals, orgId)});
            return org == null ? null : org.getString("name");
        } catch (Exception e) {
            // 部门名称非必填，查询失败不影响主流程
            logger.warn("SzxqMessageHandler getUserDeptName 查询部门失败,userId=" + userId + "," + e.getMessage());
            return null;
        }
    }

    // ==================================================================================
    // 取值与格式工具
    // ==================================================================================

    /**
     * 业务名称：toDoInfo.content > toDoInfo.title > "流程待办+实例号"，并按平台上限截断。
     */
    private String buildTitle(ToDoInfo toDoInfo, String piid) {
        String title = null;
        if (toDoInfo != null) {
            title = toDoInfo.getContent();
            if (StringUtils.isBlank(title)) {
                title = toDoInfo.getTitle();
            }
        }
        if (StringUtils.isBlank(title)) {
            title = "流程待办 " + piid;
        }
        return title.length() > MAX_TITLE_LENGTH ? title.substring(0, MAX_TITLE_LENGTH) : title;
    }

    /**
     * 电脑端办理地址，必填且不超过 1000 字符。
     */
    private String buildDetailUrl(ToDoInfo toDoInfo) {
        String url = toDoInfo == null ? null : toDoInfo.getUrl();
        if (StringUtils.isBlank(url)) {
            throw new KDBizException("待办链接为空，无法推送数智湘勤统一待办");
        }
        if (url.length() > MAX_DETAIL_URL_LENGTH) {
            throw new KDBizException("电脑端办理地址超过 " + MAX_DETAIL_URL_LENGTH + " 个字符，无法推送：" + url.length());
        }
        return url;
    }

    /**
     * 移动端页面路由，必填且不超过 500 字符。
     * 优先使用系统参数 szxqmobileurl 模板（支持 {processInstanceId} 占位），
     * 未配置时退回待办链接。
     */
    private String buildMobileRoute(ToDoInfo toDoInfo, String piid) {
        String template = System.getProperty("szxqmobileurl");
        String route;
        if (StringUtils.isNotBlank(template)) {
            route = template.replace("{processInstanceId}", piid);
        } else {
            route = toDoInfo == null ? null : toDoInfo.getUrl();
        }
        if (StringUtils.isBlank(route)) {
            throw new KDBizException("移动端页面路由为空，无法推送数智湘勤统一待办，请配置系统参数 szxqmobileurl");
        }
        if (route.length() > MAX_MOBILE_ROUTE_LENGTH) {
            throw new KDBizException("移动端页面路由超过 " + MAX_MOBILE_ROUTE_LENGTH + " 个字符，请检查系统参数 szxqmobileurl");
        }
        return route;
    }

    /**
     * 审批动作映射为平台取值。
     * 优先从 toDoInfo.param 的 approvalType/operation/result 取，其次取 todoType，
     * 未识别的动作按 agree 推送并记录 warn，避免因个别动作导致流程卡住。
     */
    private String mapApprovalType(ToDoInfo toDoInfo) {
        String raw = null;
        if (toDoInfo != null) {
            Map<String, Object> param = toDoInfo.getParams();
            if (param != null) {
                Object value = param.get("approvalType");
                if (value == null) {
                    value = param.get("operation");
                }
                if (value == null) {
                    value = param.get("result");
                }
                if (value != null) {
                    raw = String.valueOf(value);
                }
            }
            if (StringUtils.isBlank(raw)) {
                raw = toDoInfo.getTodoType();
            }
        }
        if (StringUtils.isBlank(raw)) {
            return "agree";
        }
        String action = raw.trim().toLowerCase(Locale.ROOT);
        switch (action) {
            case "agree":
            case "approve":
            case "audit":
            case "pass":
            case "multi_agree":
            case "multi_sign":
                return "agree";
            case "refuse":
            case "multi_refuse":
                return "refuse";
            case "reject":
                return "reject";
            case "revoke":
            case "cancel":
                return "revoke";
            case "stop":
            case "terminate":
                return "stop";
            case "transfer":
            case "set_assignee":
                return "transfer";
            case "forward":
                return "forward";
            default:
                logger.warn("SzxqMessageHandler mapApprovalType 未识别的审批动作[" + raw + "]，按 agree 推送");
                return "agree";
        }
    }

    /**
     * 审批意见
     */
    private String getTaskComment(ToDoInfo toDoInfo) {
        if (toDoInfo == null || toDoInfo.getParams() == null) {
            return "";
        }
        Map<String, Object> param = toDoInfo.getParams();
        Object value = param.get("comment");
        if (value == null) {
            value = param.get("taskComment");
        }
        if (value == null) {
            value = param.get("opinion");
        }
        String comment = value == null ? "" : String.valueOf(value);
        return comment.length() > 2000 ? comment.substring(0, 2000) : comment;
    }

    /**
     * 解析受理人字段。兼容单个 Long、数字字符串与逗号分隔的字符串。
     */
    private List<Long> parseIdList(Object value) {
        List<Long> list = new ArrayList<>();
        if (value == null) {
            return list;
        }
        if (value instanceof Number) {
            list.add(((Number) value).longValue());
            return list;
        }
        String text = value.toString().trim();
        if (StringUtils.isBlank(text)) {
            return list;
        }
        for (String part : text.split(",")) {
            String item = part.trim();
            if (StringUtils.isBlank(item)) {
                continue;
            }
            try {
                list.add(Long.valueOf(item));
            } catch (NumberFormatException ignore) {
                logger.warn("SzxqMessageHandler parseIdList 忽略非数字受理人[" + item + "]");
            }
        }
        return list;
    }

    private int compareTime(Date left, Date right) {
        if (left == null && right == null) {
            return 0;
        }
        if (left == null) {
            return -1;
        }
        if (right == null) {
            return 1;
        }
        return left.compareTo(right);
    }

    private String formatTime(Date date) {
        if (date == null) {
            return null;
        }
        return new SimpleDateFormat(TIME_PATTERN).format(date);
    }

    private String defaultString(String value, String defaultValue) {
        return StringUtils.isBlank(value) ? defaultValue : value;
    }
}