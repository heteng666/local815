package nb66.v8015.fi.em.plugin.form;

import kd.bos.context.RequestContext;
import kd.bos.dataentity.entity.DynamicObject;
import kd.bos.dataentity.entity.DynamicObjectCollection;
import kd.bos.dataentity.metadata.IDataEntityProperty;
import kd.bos.dataentity.resource.ResManager;
import kd.bos.dataentity.utils.StringUtils;
import kd.bos.entity.AppMetadataCache;
import kd.bos.entity.datamodel.IDataModel;
import kd.bos.form.IFormView;
import kd.bos.form.control.Control;
import kd.bos.form.control.Label;
import kd.bos.form.plugin.AbstractMobFormPlugin;
import kd.bos.logging.Log;
import kd.bos.logging.LogFactory;
import kd.bos.orm.query.QCP;
import kd.bos.orm.query.QFilter;
import kd.bos.permission.api.HasPermOrgResult;
import kd.bos.servicehelper.QueryServiceHelper;
import kd.bos.servicehelper.org.OrgUnitServiceHelper;
import kd.bos.servicehelper.org.model.OrgViewTypeEnum;
import kd.bos.servicehelper.permission.PermissionServiceHelper;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.text.DecimalFormat;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Date;
import java.util.EventObject;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * @program: nb66-cosmic
 * @description: 资金流量排行
 * kd.tmc.mon.formplugin.mobile.card.MonIncExprRankCardFormPlugin
 * @author: bob
 * @create: 2026-11-26 11:25
 */
public class MonRankCardFormPluginExt extends AbstractMobFormPlugin {
    private static final Log logger = LogFactory.getLog(MonRankCardFormPluginExt.class);

    /** 交易明细实体标识 */
    private static final String ENTITY_TRANS_DETAIL = "bei_transdetail";

    /** 排行方向字段 */
    private static final String FIELD_RANK_TYPE = "rankradiovalue";

    /** 支出排行（取付款金额） */
    private static final String RANK_OUT = "outrank";

    /** 收入排行（取收款金额） */
    private static final String RANK_IN = "inrank";

    /** 卡片最多展示的排名条数 */
    private static final int RANK_SIZE = 3;

    /** 排行依据的金额字段：支出排行为付款金额，收入排行为收款金额 */
    private static final String FIELD_DEBIT_AMOUNT = "debitamount";

    private static final String FIELD_CREDIT_AMOUNT = "creditamount";

    /** 交易明细查询字段 */
    private static final String SELECT_FIELDS = "id,bizdate,biztime,oppunit,description,company.name,"
            + "currency.sign,currency.amtprecision,debitamount,creditamount";

    /** 卡片入参：统计日期区间 */
    private static final String PARAM_DATE_RANGE = "dateRange";

    /** 日期文本匹配，兼容 yyyy-MM-dd、yyyy/MM/dd、yyyy.MM.dd */
    private static final Pattern DATE_TOKEN = Pattern.compile("(\\d{4})[-/.](\\d{1,2})[-/.](\\d{1,2})");

    private static final String DATE_PATTERN = "yyyy.MM.dd";

    public void afterCreateNewData(EventObject e) {
        super.afterCreateNewData(e);
        this.loadData();
    }

    public void registerListener(EventObject e) {
        super.registerListener(e);
        this.addClickListeners(new String[]{"outrankbtn", "inrankbtn"});
    }

    public void click(EventObject evt) {
        super.click(evt);
        Control control = (Control)evt.getSource();
        switch (control.getKey()) {
            case "outrankbtn":
                this.getModel().setValue(FIELD_RANK_TYPE, RANK_OUT);
                this.loadData();
                break;
            case "inrankbtn":
                this.getModel().setValue(FIELD_RANK_TYPE, RANK_IN);
                this.loadData();
                break;

        }

    }

    /**
     * 按当前组织、日期区间与排行方向，取交易明细中金额最大的前 3 笔并装填卡片。
     */
    private void loadData() {
        loadDataFp();
        IFormView view = this.getView();
        boolean outRank = !RANK_IN.equals(this.getModel().getValue(FIELD_RANK_TYPE));
        Set<Long> orgIds = getOrgIds(view, "orgf7");
        if (orgIds.isEmpty()) {
            logger.info("资金流量排行-卡片：未解析到可统计的资金组织，不加载排行数据");
            fillRankPanels(view, null, outRank);
            return;
        }
        Date[] dateRange = resolveDateRange(view);
        DynamicObjectCollection details = queryTopTransDetails(orgIds, dateRange, outRank);
        fillRankPanels(view, details, outRank);
    }

    /**
     * 查询区间内指定方向的交易明细，按金额倒序取前 {@link #RANK_SIZE} 笔。
     */
    private DynamicObjectCollection queryTopTransDetails(Set<Long> orgIds, Date[] dateRange, boolean outRank) {
        String amountProp = outRank ? FIELD_DEBIT_AMOUNT : FIELD_CREDIT_AMOUNT;
        QFilter filter = new QFilter("company", QCP.in, new ArrayList<>(orgIds))
                .and("bizdate", QCP.large_equals, dateRange[0])
                .and("bizdate", QCP.less_than, dateRange[1])
                .and(amountProp, QCP.large_than, BigDecimal.ZERO);
        try {
            return QueryServiceHelper.query(ENTITY_TRANS_DETAIL, SELECT_FIELDS, filter.toArray(),
                    amountProp + " desc", RANK_SIZE);
        } catch (RuntimeException ex) {
            logger.error("资金流量排行-卡片：查询交易明细失败, 组织数=" + orgIds.size()
                    + ", 金额字段=" + amountProp, ex);
            return null;
        }
    }

    protected void loadDataFp() {
        this.getPageCache().put("data_status", "1");
        this.getModel().setValue("data_status", "1");
    }

    protected void loadNoDataFp() {
        this.getPageCache().put("data_status", "0");
        this.getModel().setValue("data_status", "0");
        ((Label)this.getControl("defaultlabel")).setText(ResManager.loadKDString("暂无数据", "AbstractCardFormPlugin_7", "tmc-mon-mobile", new Object[0]));
    }

    /**
     * 逐条装填排名面板，无数据的排名面板隐藏。
     */
    private void fillRankPanels(IFormView view, DynamicObjectCollection details, boolean outRank) {
        int count = details == null ? 0 : details.size();
        if (count == 0) {
            loadNoDataFp();
            return;
        }
        for (int i = 0; i < RANK_SIZE; i++) {
            if (i >= count) {
                view.setVisible(Boolean.FALSE, new String[]{"rankfp" + i});
                continue;
            }
            fillRankItem(details.get(i), i, outRank);
            view.setVisible(Boolean.TRUE, new String[]{"rankfp" + i});
        }
    }

    private void fillRankItem(DynamicObject detail, int index, boolean outRank) {
        BigDecimal amount = outRank ? detail.getBigDecimal(FIELD_DEBIT_AMOUNT) : detail.getBigDecimal(FIELD_CREDIT_AMOUNT);
        Date bizDate = detail.getDate("bizdate");
        if (bizDate == null) {
            bizDate = detail.getDate("biztime");
        }
        String orgName = detail.getString("company.name");
        String oppUnit = detail.getString("oppunit");
        String useDesc = normalize(detail.getString("description"));

        setLabelText("datelabel" + index, formatDate(bizDate));
        setLabelText("amountlabel" + index, formatAmount(detail.getString("currency.sign"),
                detail.getInt("currency.amtprecision"), amount));
        setLabelText("outorglabel" + index, String.format("组织：%1$s", orgName == null ? "" : orgName));
        setLabelText("uselabel" + index,
                StringUtils.isEmpty(useDesc) ? "用途：未标明用途" : String.format("用途：%1$s", useDesc));

        IDataModel model = this.getModel();
        model.setValue("idtext" + index, detail.getLong("id"));
        model.setValue("entityname" + index, oppUnit == null ? "" : oppUnit);
    }

    private void setLabelText(String controlKey, String text) {
        Control control = this.getControl(controlKey);
        if (control instanceof Label) {
            ((Label) control).setText(text);
        } else {
            logger.warn("资金流量排行-卡片：未找到文本控件,key=" + controlKey);
        }
    }

    private static String formatDate(Date date) {
        return date == null ? "" : new SimpleDateFormat(DATE_PATTERN).format(date);
    }

    /**
     * 按币种符号与精度格式化金额，例如 ￥1,234.00。
     */
    private static String formatAmount(String currencySign, int precision, BigDecimal amount) {
        BigDecimal value = amount == null ? BigDecimal.ZERO : amount;
        int scale = Math.max(precision, 0);
        StringBuilder pattern = new StringBuilder("#,##0");
        if (scale > 0) {
            pattern.append('.');
            for (int i = 0; i < scale; i++) {
                pattern.append('0');
            }
        }
        DecimalFormat format = new DecimalFormat(pattern.toString());
        format.setRoundingMode(RoundingMode.HALF_UP);
        return (currencySign == null ? "" : currencySign) + format.format(value);
    }

    private static String normalize(String text) {
        return text == null ? null : text.replace('\r', ' ').replace('\n', ' ').trim();
    }

    /**
     * 解析卡片入参的日期区间，返回 [起始时间, 结束时间次日零点)，便于按交易日期做左闭右开过滤。
     * 入参缺失或无法识别日期时，退回本月 1 日至当天。
     */
    private Date[] resolveDateRange(IFormView view) {
        String dateRangeText = (String)view.getFormShowParameter().getCustomParam(PARAM_DATE_RANGE);
        List<Date> dates = parseDates(dateRangeText);
        Date startDate;
        Date endDate;
        if (dates.size() >= 2) {
            startDate = dates.get(0);
            endDate = dates.get(0);
            for (Date date : dates) {
                if (date.before(startDate)) {
                    startDate = date;
                }
                if (date.after(endDate)) {
                    endDate = date;
                }
            }
        } else if (dates.size() == 1) {
            startDate = firstDayOfMonth(dates.get(0));
            endDate = dates.get(0);
        } else {
            logger.info("资金流量排行-卡片：未取得有效日期区间，按本月统计,dateRange=" + dateRangeText);
            endDate = new Date();
            startDate = firstDayOfMonth(endDate);
        }
        return new Date[]{startDate, nextDay(endDate)};
    }

    private static List<Date> parseDates(String text) {
        List<Date> dates = new ArrayList<>();
        if (StringUtils.isEmpty(text)) {
            return dates;
        }
        Matcher matcher = DATE_TOKEN.matcher(text);
        while (matcher.find()) {
            Calendar calendar = Calendar.getInstance();
            calendar.clear();
            calendar.set(Integer.parseInt(matcher.group(1)), Integer.parseInt(matcher.group(2)) - 1,
                    Integer.parseInt(matcher.group(3)));
            dates.add(calendar.getTime());
        }
        return dates;
    }

    private static Date firstDayOfMonth(Date date) {
        Calendar calendar = Calendar.getInstance();
        calendar.setTime(date);
        calendar.set(Calendar.DAY_OF_MONTH, 1);
        calendar.set(Calendar.HOUR_OF_DAY, 0);
        calendar.set(Calendar.MINUTE, 0);
        calendar.set(Calendar.SECOND, 0);
        calendar.set(Calendar.MILLISECOND, 0);
        return calendar.getTime();
    }

    private static Date nextDay(Date date) {
        Calendar calendar = Calendar.getInstance();
        calendar.setTime(date);
        calendar.set(Calendar.HOUR_OF_DAY, 0);
        calendar.set(Calendar.MINUTE, 0);
        calendar.set(Calendar.SECOND, 0);
        calendar.set(Calendar.MILLISECOND, 0);
        calendar.add(Calendar.DAY_OF_MONTH, 1);
        return calendar.getTime();
    }

    protected Set<Long> getOrgIds(IFormView view, String propName) {
        Object orgf7 = getProp(view, propName);
        Object ids;
        String orgview;
        if (orgf7 == null) {
            orgview =  (String)view.getFormShowParameter().getCustomParam("orgIds");
            if (StringUtils.isEmpty(orgview)) {
                ids = new ArrayList(getPermOrgs());
            } else {
                ids = (List) Stream.of(orgview.split(",")).map(Long::parseLong).collect(Collectors.toList());
            }
        } else {
            DynamicObjectCollection orgRefs = (DynamicObjectCollection)orgf7;
            ids = (List)orgRefs.stream().map((org) -> {
                return org.getLong("fbasedataid_id");
            }).collect(Collectors.toList());
        }
        orgview = getOutOrgview(view);
        if (orgview == null) {
            orgview = "08";
        }
        List<Long> subordinateOrgs = OrgUnitServiceHelper.getAllSubordinateOrgs(Long.valueOf(String.valueOf(orgview)), (List)ids, true);
        Set<Long> permOrgs = getPermOrgs();
        subordinateOrgs.retainAll(permOrgs);
        return new HashSet(subordinateOrgs);
    }

    public static String getOutOrgview(IFormView view) {
        Object orgview = getProp(view, "orgview_id");
        return orgview != null && !Objects.equals(orgview, 0L) ? String.valueOf(orgview) : (String)view.getFormShowParameter().getCustomParam("orgview");
    }
    public static Object getProp(IFormView view, String propName) {
        IDataEntityProperty prop = view.getModel().getProperty(propName);
        return prop != null ? view.getModel().getValue(propName) : null;
    }
    protected Set<Long> getPermOrgs() {
        List<Object> orgId = getAuthorizedBankOrgId(RequestContext.get().getCurrUserId(), "mon", "mon_index_card_m", "47150e89000000ac");
        return (Set)orgId.stream().map((id) -> {
            return (Long)id;
        }).collect(Collectors.toSet());



    }
    public static List<Object> getAuthorizedBankOrgId(Long userID, String appId, String entityID, String permissionItem) {
        QFilter filter = getAuthorizedBankOrgFilter(userID, appId, entityID, permissionItem);
        return QueryServiceHelper.queryPrimaryKeys("bos_org", filter.toArray(), (String)null, 100000);
    }
    public static QFilter getAuthorizedBankOrgFilter(Long userID, String appId, String entityID, String permissionItem) {
        List<Long> orgIdList = getCacheUserPermission(userID, appId, entityID, permissionItem);
        QFilter filter = (new QFilter("fisbankroll", "=", "1")).and("enable", "=", "1");
        if (orgIdList != null) {
            filter = filter.and("id", "in", orgIdList);
        }

        return filter;
    }

    public static List<Long> getCacheUserPermission(Long userId, String appId, String entityId, String permItem) {
        logger.info("查询组织权限appId=" + appId);
        if (StringUtils.isNotEmpty(appId)) {
            appId = AppMetadataCache.getAppInfo(appId).getId();
        }

        HasPermOrgResult result = PermissionServiceHelper.getAllPermOrgs(userId, OrgViewTypeEnum.IS_BANKROLL.getViewType(), appId, entityId, permItem);
        if (result.hasAllOrgPerm()) {
            logger.info("userId={},appId={},entityId={},permItem={}, 有权限组织记录数为0", new Object[]{userId, appId, entityId, permItem});
            return null;
        } else {
            List<Long> orgIds = result.getHasPermOrgs();
            logger.info("userId={},appId={},entityId={},permItem={}, 有权限组织记录数: {}", new Object[]{userId, appId, entityId, permItem, orgIds.size()});
            return orgIds;
        }
    }
}