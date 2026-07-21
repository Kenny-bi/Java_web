package com.aviation.utils;

import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 模型调用工具类：封装对 Python Flask AI 服务的 HTTP 调用
 * 参考 0720-work 的 ModelCallUtil 设计：静态方法 + 通用 POST + 本地降级
 *
 * 设计要点：
 * 1. Flask 不可用或返回 error 时，自动走 local* 降级方法，不抛异常给 Servlet
 * 2. 返回 Map（与 Flask 正常返回结构一致），Servlet 可直接透传给前端
 * 3. 降级时返回的 Map 多带一个 degraded=true 标记，前端可选提示
 */
public class ModelCallUtil {
    // Python Flask AI 服务地址
    private static final String PYTHON_SERVICE_URL = "http://127.0.0.1:5000";
    // 超时时间 5s
    private static final int TIME_OUT = 5000;
    // JSON 处理器
    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();


    /**
     * 库存需求预测：调用 Flask /predict/stock
     *
     * @param history      按天累计库存序列（至少 2 个点）
     * @param currentStock 当前库存
     * @param minStock     最低库存警戒值
     * @param predictDays  预测天数
     * @return Map 含 predictions/slope/intercept/replenishment
     */
    @SuppressWarnings("unchecked")
    public static Map<String, Object> callStockModel(List<Integer> history, int currentStock,
                                                     int minStock, int predictDays) {
        Map<String, Object> reqMap = new HashMap<>();
        reqMap.put("history", history);
        reqMap.put("current_stock", currentStock);
        reqMap.put("min_stock", minStock);
        reqMap.put("predict_days", predictDays);
        String url = PYTHON_SERVICE_URL + "/predict/stock";
        try {
            String respJSON = sendPostRequest(url, reqMap);
            Map<String, Object> data = OBJECT_MAPPER.readValue(respJSON, Map.class);
            if (data.containsKey("error")) {
                System.out.println("===>库存预测接口返回错误:" + data.get("error"));
                return localStockPredict(history, currentStock, minStock, predictDays);
            }
            return data;
        } catch (Exception ex) {
            ex.printStackTrace();
            return localStockPredict(history, currentStock, minStock, predictDays);
        }
    }


    /**
     * 供应商风险评估：调用 Flask /assess/supplier
     */
    @SuppressWarnings("unchecked")
    public static Map<String, Object> callSupplierModel(double deliveryRate, double qualityRate,
                                                       double responseHours, double cooperationYears,
                                                       double lowStockRatio) {
        Map<String, Object> reqMap = new HashMap<>();
        reqMap.put("delivery_rate", deliveryRate);
        reqMap.put("quality_rate", qualityRate);
        reqMap.put("response_hours", responseHours);
        reqMap.put("cooperation_years", cooperationYears);
        reqMap.put("low_stock_ratio", lowStockRatio);
        String url = PYTHON_SERVICE_URL + "/assess/supplier";
        try {
            String respJSON = sendPostRequest(url, reqMap);
            Map<String, Object> data = OBJECT_MAPPER.readValue(respJSON, Map.class);
            if (data.containsKey("error")) {
                System.out.println("===>供应商评估接口返回错误:" + data.get("error"));
                return localSupplierAssess(deliveryRate, qualityRate, responseHours, cooperationYears, lowStockRatio);
            }
            return data;
        } catch (Exception ex) {
            ex.printStackTrace();
            return localSupplierAssess(deliveryRate, qualityRate, responseHours, cooperationYears, lowStockRatio);
        }
    }


    /**
     * 元件智能分类：调用 Flask /classify/component
     */
    @SuppressWarnings("unchecked")
    public static Map<String, Object> callClassifyModel(String text) {
        Map<String, Object> reqMap = new HashMap<>();
        reqMap.put("text", text);
        String url = PYTHON_SERVICE_URL + "/classify/component";
        try {
            String respJSON = sendPostRequest(url, reqMap);
            Map<String, Object> data = OBJECT_MAPPER.readValue(respJSON, Map.class);
            if (data.containsKey("error")) {
                System.out.println("===>元件分类接口返回错误:" + data.get("error"));
                return localClassify(text);
            }
            return data;
        } catch (Exception ex) {
            ex.printStackTrace();
            return localClassify(text);
        }
    }


    /**
     * 通用 POST 请求：自动把 Map 序列化为 JSON 发送，返回响应字符串
     */
    private static String sendPostRequest(String urlStr, Map<String, Object> data) throws Exception {
        URL url = new URL(urlStr);
        HttpURLConnection conn = (HttpURLConnection) url.openConnection();
        conn.setConnectTimeout(TIME_OUT);
        conn.setReadTimeout(TIME_OUT);
        conn.setRequestMethod("POST");
        conn.setDoOutput(true);
        conn.setRequestProperty("Content-Type", "application/json;charset=utf-8");

        String reqBody = OBJECT_MAPPER.writeValueAsString(data);
        try (OutputStreamWriter writer = new OutputStreamWriter(conn.getOutputStream(), StandardCharsets.UTF_8)) {
            writer.write(reqBody);
            writer.flush();
        }

        InputStream inputStream;
        int code = conn.getResponseCode();
        if (code >= 200 && code < 300) {
            inputStream = conn.getInputStream();
        } else {
            inputStream = conn.getErrorStream();
        }

        StringBuilder strb = new StringBuilder();
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(inputStream, StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                strb.append(line);
            }
        }
        conn.disconnect();
        return strb.toString();
    }


    // ===== 本地降级逻辑（Flask 不可用时兜底，返回结构与 Flask 正常返回一致）=====

    /**
     * 库存预测降级：加权平均 + 趋势外推（参考 0720-work localPredict）
     */
    private static Map<String, Object> localStockPredict(List<Integer> history, int currentStock,
                                                        int minStock, int predictDays) {
        // 越靠后的数据权重越大
        double totalWeight = 0, weightedSum = 0;
        for (int i = 0; i < history.size(); i++) {
            double weight = i + 1;
            weightedSum += history.get(i) * weight;
            totalWeight += weight;
        }
        double avg = weightedSum / totalWeight;
        double trend = history.size() > 1
                ? (history.get(history.size() - 1) - history.get(0)) / (double) (history.size() - 1)
                : 0;

        List<Double> predictions = new ArrayList<>();
        double minPred = Double.MAX_VALUE;
        for (int i = 1; i <= predictDays; i++) {
            double p = Math.max(0, avg + trend * 3 + trend * i);
            predictions.add(Math.round(p * 10) / 10.0);
            minPred = Math.min(minPred, p);
        }
        double predictedMin = Math.max(0, minPred);
        boolean needReplenish = predictedMin < minStock;
        int suggestQty = needReplenish ? Math.max((int) (minStock * 1.5) - currentStock, 0) : 0;
        String urgency = predictedMin < minStock * 0.5 ? "紧急" : (needReplenish ? "建议" : "正常");

        Map<String, Object> replenishment = new HashMap<>();
        replenishment.put("need_replenish", needReplenish);
        replenishment.put("suggest_quantity", suggestQty);
        replenishment.put("urgency", urgency);
        replenishment.put("predicted_min", Math.round(predictedMin * 10) / 10.0);

        Map<String, Object> result = new HashMap<>();
        result.put("predictions", predictions);
        result.put("slope", Math.round(trend * 10000) / 10000.0);
        result.put("intercept", Math.round(avg * 10000) / 10000.0);
        result.put("replenishment", replenishment);
        result.put("degraded", true);
        return result;
    }

    /**
     * 供应商评估降级：规则评分
     */
    private static Map<String, Object> localSupplierAssess(double deliveryRate, double qualityRate,
                                                           double responseHours, double cooperationYears,
                                                           double lowStockRatio) {
        double score = deliveryRate * 0.3 + qualityRate * 0.3 - responseHours * 0.2
                + cooperationYears * 0.1 - lowStockRatio * 0.1;
        String level = score > 80 ? "low" : (score > 60 ? "medium" : "high");

        Map<String, Object> probs = new HashMap<>();
        probs.put("low", 0.5);
        probs.put("medium", 0.3);
        probs.put("high", 0.2);

        Map<String, Object> result = new HashMap<>();
        result.put("risk_level", level);
        result.put("confidence", 0.75);
        result.put("probabilities", probs);
        result.put("degraded", true);
        return result;
    }

    /**
     * 元件分类降级：关键词匹配
     */
    private static Map<String, Object> localClassify(String text) {
        int catId = 1;
        String catName = "航空传感器";
        if (containsAny(text, "插头", "连接器", "插座", "接头", "接插件")) {
            catId = 2; catName = "航空连接器";
        } else if (containsAny(text, "板", "PCB", "电路", "板卡")) {
            catId = 3; catName = "航空电路板";
        } else if (containsAny(text, "线", "缆", "线束")) {
            catId = 4; catName = "航空线缆";
        } else if (containsAny(text, "显示", "仪表", "指示", "仪")) {
            catId = 5; catName = "航空仪表";
        } else if (containsAny(text, "电源", "供电", "逆变", "配电")) {
            catId = 6; catName = "航空电源模块";
        }

        Map<String, Object> top = new HashMap<>();
        top.put("category_id", catId);
        top.put("category_name", catName);
        top.put("confidence", 0.6);

        List<Map<String, Object>> results = new ArrayList<>();
        results.add(top);

        Map<String, Object> result = new HashMap<>();
        result.put("results", results);
        result.put("degraded", true);
        return result;
    }

    private static boolean containsAny(String text, String... keywords) {
        if (text == null) return false;
        for (String kw : keywords) {
            if (text.contains(kw)) return true;
        }
        return false;
    }
}
