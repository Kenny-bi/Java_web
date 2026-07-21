package com.aviation.controller;

import com.aviation.dao.ComponentDao;
import com.aviation.dao.InventoryRecordDao;
import com.aviation.dao.SupplierEvalDao;
import com.aviation.entity.Component;
import com.aviation.entity.SupplierEvaluation;
import com.aviation.entity.User;
import com.aviation.utils.AuthUtil;
import com.aviation.utils.ModelCallUtil;
import com.fasterxml.jackson.databind.ObjectMapper;

import javax.servlet.ServletException;
import javax.servlet.annotation.WebServlet;
import javax.servlet.http.HttpServlet;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 智能分析 Servlet
 * 模型调用统一走 ModelCallUtil（参考 0720-work：Servlet 只编排，不写 HTTP/模型细节）
 * action=stock    -> 库存需求预测
 * action=supplier -> 供应商风险评估
 * action=classify -> 元件智能分类
 */
@WebServlet(name = "PredictionServlet", urlPatterns = "/prediction")
public class PredictionServlet extends HttpServlet {

    private ObjectMapper objectMapper = new ObjectMapper();
    private ComponentDao componentDao = new ComponentDao();
    private InventoryRecordDao recordDao = new InventoryRecordDao();
    private SupplierEvalDao supplierEvalDao = new SupplierEvalDao();

    @Override
    protected void doGet(HttpServletRequest req, HttpServletResponse resp)
            throws ServletException, IOException {
        req.setCharacterEncoding("UTF-8");
        resp.setContentType("application/json;charset=UTF-8");
        resp.setCharacterEncoding("UTF-8");

        HashMap<String, Object> result = new HashMap<>();
        String action = req.getParameter("action");

        try {
            User currentUser = AuthUtil.getLoginUser(req);
            if (currentUser == null) {
                result.put("code", 401);
                result.put("msg", "请先登录");
                resp.getWriter().write(objectMapper.writeValueAsString(result));
                return;
            }

            if ("stock".equals(action)) {
                handleStockPrediction(req, result);
            } else if ("supplier".equals(action)) {
                handleSupplierAssessment(req, result);
            } else if ("classify".equals(action)) {
                handleComponentClassify(req, result);
            } else {
                result.put("code", 400);
                result.put("msg", "未知操作，支持: stock, supplier, classify");
            }
        } catch (Exception e) {
            e.printStackTrace();
            result.put("code", 500);
            result.put("msg", "服务器内部错误: " + e.getMessage());
        }

        resp.getWriter().write(objectMapper.writeValueAsString(result));
    }

    /**
     * 库存预测：查历史累计库存 -> 调模型 -> 返回
     * 模型调用走 ModelCallUtil，Flask 不可用时自动降级，不会抛异常
     */
    private void handleStockPrediction(HttpServletRequest req, HashMap<String, Object> result) {
        String idStr = req.getParameter("componentId");
        String daysStr = req.getParameter("days");
        int componentId = (idStr != null && !idStr.isEmpty()) ? Integer.parseInt(idStr) : 1;
        int predictDays = (daysStr != null && !daysStr.isEmpty()) ? Integer.parseInt(daysStr) : 7;

        Component comp = componentDao.findById(componentId);
        if (comp == null) {
            result.put("code", 404);
            result.put("msg", "元件不存在");
            return;
        }

        // 查按天累计库存序列作为模型输入
        List<Map<String, Object>> dailyStock = recordDao.findDailyCumulativeStock(componentId);
        List<Integer> history = new ArrayList<>();
        List<String> historyDates = new ArrayList<>();
        for (Map<String, Object> item : dailyStock) {
            history.add(((Number) item.get("cumulative")).intValue());
            historyDates.add((String) item.get("date"));
        }
        if (history.size() < 2) {
            result.put("code", 400);
            result.put("msg", "该元件历史出入库记录不足，无法预测（至少需要 2 天数据）");
            return;
        }

        // 调用模型工具（Flask 不可用时自动降级）
        Map<String, Object> data = ModelCallUtil.callStockModel(
                history, comp.getStockQuantity(), comp.getMinStock(), predictDays);

        result.put("code", 200);
        result.put("msg", "预测成功");
        result.put("data", data);
        result.put("componentName", comp.getName());
        result.put("partNumber", comp.getPartNumber());
        result.put("minStock", comp.getMinStock());
        result.put("currentStock", comp.getStockQuantity());
        result.put("history", history);
        result.put("historyDates", historyDates);
    }

    /**
     * 供应商评估：查最新评估记录 -> 调模型 -> 返回
     */
    private void handleSupplierAssessment(HttpServletRequest req, HashMap<String, Object> result) {
        String idStr = req.getParameter("supplierId");
        if (idStr == null || idStr.isEmpty()) {
            result.put("code", 400);
            result.put("msg", "参数 supplierId 不能为空");
            return;
        }
        int supplierId = Integer.parseInt(idStr);

        SupplierEvaluation eval = supplierEvalDao.findLatestBySupplierId(supplierId);
        // 无评估记录用默认值（Flask 端也有兜底）
        double deliveryRate = 85, qualityRate = 90, responseHours = 10, cooperationYears = 2, lowStockRatio = 20;
        if (eval != null) {
            deliveryRate = eval.getDeliveryRate();
            qualityRate = eval.getQualityRate();
            responseHours = eval.getResponseHours();
            cooperationYears = eval.getCooperationYears();
            lowStockRatio = eval.getLowStockRatio();
        }

        // 调用模型工具
        Map<String, Object> data = ModelCallUtil.callSupplierModel(
                deliveryRate, qualityRate, responseHours, cooperationYears, lowStockRatio);

        result.put("code", 200);
        result.put("msg", "评估成功");
        result.put("data", data);
        // 附带原始评估指标供前端雷达图展示
        result.put("evaluation", eval);
    }

    /**
     * 元件分类：读请求体文本 -> 调模型 -> 返回
     */
    private void handleComponentClassify(HttpServletRequest req, HashMap<String, Object> result) throws IOException {
        Map<String, Object> body = objectMapper.readValue(req.getInputStream(), Map.class);
        String text = body == null ? null : (String) body.get("text");
        if (text == null || text.trim().isEmpty()) {
            result.put("code", 400);
            result.put("msg", "参数 text 不能为空");
            return;
        }

        // 调用模型工具
        Map<String, Object> data = ModelCallUtil.callClassifyModel(text);

        result.put("code", 200);
        result.put("msg", "分类成功");
        result.put("data", data);
    }

    @Override
    protected void doPost(HttpServletRequest req, HttpServletResponse resp)
            throws ServletException, IOException {
        doGet(req, resp);
    }
}
