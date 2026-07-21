package com.aviation.dao;

import com.aviation.entity.SupplierEvaluation;
import com.aviation.utils.JDBCUtils;

import java.sql.*;
import java.util.ArrayList;
import java.util.List;

/**
 * 供应商评估记录 DAO
 * 供 PredictionServlet 查询最新评估指标，再转发给 Flask 风险评估接口
 */
public class SupplierEvalDao {

    /**
     * 查询所有评估记录
     */
    public List<SupplierEvaluation> findAll() {
        List<SupplierEvaluation> list = new ArrayList<>();
        Connection conn = null;
        PreparedStatement pstmt = null;
        ResultSet rs = null;
        try {
            conn = JDBCUtils.getConnection();
            String sql = "SELECT * FROM supplier_evaluations ORDER BY id ASC";
            pstmt = conn.prepareStatement(sql);
            rs = pstmt.executeQuery();
            while (rs.next()) {
                list.add(mapRow(rs));
            }
        } catch (SQLException e) {
            e.printStackTrace();
        } finally {
            JDBCUtils.close(conn, pstmt, rs);
        }
        return list;
    }

    /**
     * 查询某供应商最新一条评估记录（按 eval_date DESC, id DESC）
     */
    public SupplierEvaluation findLatestBySupplierId(int supplierId) {
        Connection conn = null;
        PreparedStatement pstmt = null;
        ResultSet rs = null;
        try {
            conn = JDBCUtils.getConnection();
            String sql = "SELECT * FROM supplier_evaluations WHERE supplier_id = ? ORDER BY eval_date DESC, id DESC LIMIT 1";
            pstmt = conn.prepareStatement(sql);
            pstmt.setInt(1, supplierId);
            rs = pstmt.executeQuery();
            if (rs.next()) {
                return mapRow(rs);
            }
        } catch (SQLException e) {
            e.printStackTrace();
        } finally {
            JDBCUtils.close(conn, pstmt, rs);
        }
        return null;
    }

    private SupplierEvaluation mapRow(ResultSet rs) throws SQLException {
        SupplierEvaluation eval = new SupplierEvaluation();
        eval.setId(rs.getInt("id"));
        eval.setSupplierId(rs.getInt("supplier_id"));
        eval.setEvalDate(rs.getString("eval_date"));
        eval.setDeliveryRate(rs.getDouble("delivery_rate"));
        eval.setQualityRate(rs.getDouble("quality_rate"));
        eval.setResponseHours(rs.getDouble("response_hours"));
        eval.setCooperationYears(rs.getDouble("cooperation_years"));
        eval.setLowStockRatio(rs.getDouble("low_stock_ratio"));
        eval.setRiskLevel(rs.getString("risk_level"));
        eval.setCreateTime(rs.getString("create_time"));
        return eval;
    }
}
