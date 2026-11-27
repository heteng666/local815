package nb66.v8015.fi.em.plugin.form;

import java.util.ArrayList;
import java.util.EventObject;
import java.util.List;

import kd.bos.dataentity.entity.DynamicObject;
import kd.bos.form.field.BasedataEdit;
import kd.bos.form.field.events.BeforeF7SelectEvent;
import kd.bos.form.field.events.BeforeF7SelectListener;
import kd.bos.form.plugin.AbstractFormPlugin;
import kd.bos.logging.Log;
import kd.bos.logging.LogFactory;
import kd.bos.orm.query.QCP;
import kd.bos.orm.query.QFilter;

/**
 * 银行账户基础资料过滤插件。
 *
 * <p>业务规则：单据上的银行账户（bankaccountf7）弹出选择前，按当前单据组织字段（orgf7，多选基础资料）
 * 已选择的组织值，只允许选择申请公司（bd_accountbanks.company）在这些组织范围内的银行账户。</p>
 *
 * <p>orgf7 未选择组织时不放开银行账户范围，直接阻止弹出并提示先选择组织。</p>
 *
 * @author nb66
 * @since 2026/11/26
 */
public class BankAccountCompanyFilterPlugin extends AbstractFormPlugin implements BeforeF7SelectListener {

    private static final Log LOGGER = LogFactory.getLog(BankAccountCompanyFilterPlugin.class);

    /** 银行账户 F7 字段标识 */
    private static final String FIELD_BANK_ACCOUNT = "bankaccountf7";

    /** 组织多选字段标识 */
    private static final String FIELD_ORG = "orgf7";

    /** 银行账户基础资料（bd_accountbanks）中“申请公司”字段标识 */
    private static final String PROP_COMPANY = "company";

    /** 基础资料内码字段标识 */
    private static final String PROP_ID = "id";

    @Override
    public void registerListener(EventObject e) {
        super.registerListener(e);
        BasedataEdit bankAccountEdit = (BasedataEdit) getControl(FIELD_BANK_ACCOUNT);
        if (bankAccountEdit == null) {
            LOGGER.warn("BankAccountCompanyFilterPlugin 未找到银行账户字段控件,fieldKey=" + FIELD_BANK_ACCOUNT);
            return;
        }
        bankAccountEdit.addBeforeF7SelectListener(this);
    }

    @Override
    public void beforeF7Select(BeforeF7SelectEvent evt) {
        if (!FIELD_BANK_ACCOUNT.equals(evt.getProperty().getName())) {
            return;
        }
        List<Long> orgIds = getSelectedOrgIds();
        if (orgIds.isEmpty()) {
            evt.setCancel(true);
            getView().showTipNotification("请先选择组织，再选择银行账户");
            return;
        }
        evt.addCustomQFilter(new QFilter(PROP_COMPANY, QCP.in, orgIds));
    }

    /**
     * 读取 orgf7 多选组织字段当前选中的组织内码，去重后返回。
     */
    private List<Long> getSelectedOrgIds() {
        List<Long> orgIds = new ArrayList<>();
        collectOrgIds(orgIds, getModel().getValue(FIELD_ORG));
        return orgIds;
    }

    private void collectOrgIds(List<Long> orgIds, Object orgValue) {
        if (orgValue == null) {
            return;
        }
        if (orgValue instanceof Iterable) {
            for (Object item : (Iterable<?>) orgValue) {
                addOrgId(orgIds, item);
            }
            return;
        }
        if (orgValue instanceof Object[]) {
            for (Object item : (Object[]) orgValue) {
                addOrgId(orgIds, item);
            }
            return;
        }
        addOrgId(orgIds, orgValue);
    }

    private void addOrgId(List<Long> orgIds, Object item) {
        if (!(item instanceof DynamicObject)) {
            return;
        }
        Long orgId = ((DynamicObject) item).getDynamicObject("fbasedataid").getLong(PROP_ID);
        if (orgId == null || orgId.longValue() <= 0L || orgIds.contains(orgId)) {
            return;
        }
        orgIds.add(orgId);
    }
}