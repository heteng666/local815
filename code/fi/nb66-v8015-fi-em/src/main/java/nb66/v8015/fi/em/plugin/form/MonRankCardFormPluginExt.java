package nb66.v8015.fi.em.plugin.form;

import kd.bos.context.RequestContext;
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
import kd.bos.orm.query.QFilter;
import kd.bos.permission.api.HasPermOrgResult;
import kd.bos.servicehelper.QueryServiceHelper;
import kd.bos.servicehelper.org.OrgUnitServiceHelper;
import kd.bos.servicehelper.org.model.OrgViewTypeEnum;
import kd.bos.servicehelper.permission.PermissionServiceHelper;

import java.util.ArrayList;
import java.util.EventObject;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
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
                this.getModel().setValue("rankradiovalue", "outrank");
                this.loadData();
                break;
            case "inrankbtn":
                this.getModel().setValue("rankradiovalue", "inrank");
                this.loadData();
                break;

        }

    }

    private void loadData() {
        this.getPageCache().put("data_status", "1");
        this.getModel().setValue("data_status", "1");
        IFormView view = this.getView();
        Set<Long> orgf7 = getOrgIds(view, "orgf7");
        String dateRangeJson = (String)this.getView().getFormShowParameter().getCustomParam("dateRange");

        IDataModel model = this.getModel();
        //根据条件查询交易明细 bei_transdetail



        int bjNum = 3;
        for(int i = 0; i < bjNum; ++i) {
            ((Label)this.getControl("datelabel" + i)).setText("2026.11.26");
            ((Label)this.getControl("amountlabel" + i)).setText("$5.34");
            ((Label)this.getControl("outorglabel" + i)).setText(String.format(ResManager.loadKDString("组织：%1$s", "MonIncExprRankCardFormPlugin_9", "tmc-mon-mobile", new Object[0]), "资源无限公司"));
            model.setValue("idtext" + i, 1L);
            model.setValue("entityname" + i, "资源无限公司");
            boolean setUse = false;

            ((Label)this.getControl("uselabel" + i)).setText(String.format(ResManager.loadKDString("用途：%1$s", "MonIncExprRankCardFormPlugin_10", "tmc-mon-mobile", new Object[0]), "测试使用"));

            if (!setUse) {
                ((Label)this.getControl("uselabel" + i)).setText(ResManager.loadKDString("用途：未标明用途", "MonIncExprRankCardFormPlugin_11", "tmc-mon-mobile", new Object[0]));
            }

            view.setVisible(Boolean.TRUE, new String[]{"rankfp" + i});
        }

        int maxNum = 3;

        for(int j = bjNum; j < maxNum; ++j) {
            view.setVisible(Boolean.FALSE, new String[]{"rankfp" + j});
        }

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