package com.aviation.entity;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;
import lombok.ToString;

/**
 * 供应商评估记录实体（对应 supplier_evaluations 表）
 * 供 KNN 供应商风险模型训练/推理使用
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
@ToString
public class SupplierEvaluation {
    private Integer id;
    private Integer supplierId;
    private String evalDate;
    private Double deliveryRate;
    private Double qualityRate;
    private Double responseHours;
    private Double cooperationYears;
    private Double lowStockRatio;
    private String riskLevel;
    private String createTime;
}
