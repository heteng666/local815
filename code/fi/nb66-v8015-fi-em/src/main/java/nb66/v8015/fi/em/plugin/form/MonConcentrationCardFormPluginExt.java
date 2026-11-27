package nb66.v8015.fi.em.plugin.form;

import kd.bos.dataentity.resource.ResManager;
import kd.bos.form.chart.GaugeChart;
import kd.bos.form.chart.GaugeSeries;
import kd.bos.form.plugin.AbstractMobFormPlugin;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EventObject;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * @program: nb66-cosmic
 * @description: 资金集中度设置
 * kd.tmc.mon.formplugin.mobile.card.MonFundConcentrationCardFormPlugin
 * @author: bob
 * @create: 2026-11-26 11:20
 */
public class MonConcentrationCardFormPluginExt extends AbstractMobFormPlugin {
    public void afterCreateNewData(EventObject e) {
        super.afterCreateNewData(e);
        this.loadConcentration(new BigDecimal("88"), true);

    }
    private void loadConcentration(BigDecimal concRate, Boolean subAcctInPool) {
        this.getPageCache().put("data_status", "1");
        this.getModel().setValue("data_status", "1");
        BigDecimal percent = new BigDecimal("48");
        if (percent != null) {
            GaugeChart gaugeChart = (GaugeChart)this.getControl("gaugechart");
            gaugeChart.clearData();
            GaugeSeries series = gaugeChart.createSeries(ResManager.loadKDString("资金集中度", "MonFundConcentrationCardFormPlugin_0", "tmc-mon-mobile", new Object[0]));
            ArrayList<Object> data = new ArrayList();
            Map<String, Object> item = new HashMap();
            item.put("value", percent);
//            item.put("value2", new BigDecimal("88"));
            data.add(item);
            series.setPropValue("data", data);
            series.setPropValue("center", new String[]{"50%", "78%"});
            series.setPropValue("radius", 96);
            series.setPropValue("startAngle", 180);
            series.setPropValue("endAngle", 0);
            series.setPropValue("splitNum", 20);
            series.setPropValue("splitLine", Collections.singletonMap("show", Boolean.FALSE));
            series.setPropValue("axisLabel", Collections.singletonMap("show", Boolean.FALSE));
            Map<String, Object> pointerMap = new HashMap();
            pointerMap.put("show", Boolean.TRUE);
            pointerMap.put("length", 66);
            pointerMap.put("width", 3);
            series.setPropValue("pointer", pointerMap);
            Map<String, Object> detailMap = new HashMap();
            detailMap.put("color", "#333333");
            detailMap.put("fontSize", 18);
            detailMap.put("fontWeight", "normal");
            detailMap.put("offsetCenter", new int[]{0, 20});
            detailMap.put("formatter", "function (value) {return value.toFixed(2) + '%';}");
            series.setPropValue("detail", detailMap);
            Map<String, Object> axisLineStyleMap = new HashMap();
            axisLineStyleMap.put("width", 16);
            axisLineStyleMap.put("color", new Object[]{new Object[]{concRate.divide(new BigDecimal(100), 4, 4), "#FFCA1A"}, new Object[]{1, "#276FF5"}});
            series.setPropValue("axisLine", Collections.singletonMap("lineStyle", axisLineStyleMap));
            series.setPropValue("axisTick", Collections.singletonMap("show", Boolean.FALSE));
            List<Object> detailFuncPath = new ArrayList();
            detailFuncPath.add("detail");
            detailFuncPath.add("formatter");
            series.addFuncPath(detailFuncPath);
            GaugeSeries seriesForAxisTick = gaugeChart.createSeries("seriesForAxisTick");
            seriesForAxisTick.setPropValue("center", new String[]{"50%", "78%"});
            seriesForAxisTick.setPropValue("radius", 70);
            seriesForAxisTick.setPropValue("startAngle", 180);
            seriesForAxisTick.setPropValue("endAngle", 0);
            Map<String, Object> axisTickMap2 = new HashMap();
            axisTickMap2.put("length", 2);
            axisTickMap2.put("splitNumber", 5);
            Map<String, Object> axisTickLineStyleMap = new HashMap();
            axisTickLineStyleMap.put("width", 2);
            axisTickLineStyleMap.put("color", "#276FF5");
            axisTickMap2.put("lineStyle", axisTickLineStyleMap);
            seriesForAxisTick.setPropValue("axisTick", axisTickMap2);
            seriesForAxisTick.setPropValue("detail", Collections.singletonMap("show", Boolean.FALSE));
            seriesForAxisTick.setPropValue("splitLine", Collections.singletonMap("show", Boolean.FALSE));
            seriesForAxisTick.setPropValue("axisLabel", Collections.singletonMap("show", Boolean.FALSE));
            seriesForAxisTick.setPropValue("axisLine", Collections.singletonMap("lineStyle", Collections.singletonMap("width", 0)));
            gaugeChart.refresh();
        }
    }
}