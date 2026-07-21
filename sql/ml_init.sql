-- =============================================
-- 航空电子元件库存管理系统 - ML 模块数据库初始化脚本
-- 新增 supplier_evaluations 表（供应商历史评估记录，供 KNN 风险模型训练）
-- 前置：已执行 init.sql（本脚本依赖 suppliers 表存在）
-- 可重复执行：先 DROP 再 CREATE
-- =============================================

CREATE DATABASE IF NOT EXISTS `aviation_inventory` DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_general_ci;
USE `aviation_inventory`;

-- 临时关闭外键检查，避免 DROP 顺序问题
SET FOREIGN_KEY_CHECKS = 0;

-- 供应商评估记录表（新增，不影响现有 5 张表）
DROP TABLE IF EXISTS `supplier_evaluations`;
CREATE TABLE `supplier_evaluations` (
    `id` INT PRIMARY KEY AUTO_INCREMENT COMMENT '评估ID',
    `supplier_id` INT NOT NULL COMMENT '供应商ID',
    `eval_date` DATE NOT NULL COMMENT '评估日期',
    `delivery_rate` DECIMAL(5,2) COMMENT '交付及时率(%)',
    `quality_rate` DECIMAL(5,2) COMMENT '质量合格率(%)',
    `response_hours` DECIMAL(5,1) COMMENT '平均响应时间(小时)',
    `cooperation_years` DECIMAL(4,1) COMMENT '合作年限',
    `low_stock_ratio` DECIMAL(5,2) COMMENT '供货元件低库存比例(%)',
    `risk_level` VARCHAR(20) DEFAULT 'low' COMMENT '风险等级: low/medium/high',
    `create_time` DATETIME DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    FOREIGN KEY (`supplier_id`) REFERENCES `suppliers`(`id`)
) COMMENT '供应商评估记录表';

-- 初始化数据：为 8 家供应商各插入 2 条历史评估记录（共 15 条）
INSERT INTO `supplier_evaluations` (`supplier_id`, `eval_date`, `delivery_rate`, `quality_rate`, `response_hours`, `cooperation_years`, `low_stock_ratio`, `risk_level`) VALUES
(1, '2026-01-15', 98.5, 99.2, 2.0, 8.0, 5.0, 'low'),
(1, '2026-04-15', 97.8, 98.8, 2.5, 8.3, 8.0, 'low'),
(2, '2026-01-15', 96.0, 99.5, 3.0, 6.0, 3.0, 'low'),
(2, '2026-04-15', 95.5, 99.0, 3.5, 6.3, 5.0, 'low'),
(3, '2026-01-15', 94.0, 97.5, 4.0, 5.0, 10.0, 'low'),
(3, '2026-04-15', 93.5, 97.0, 4.5, 5.3, 12.0, 'medium'),
(4, '2026-01-15', 92.0, 98.0, 5.0, 4.0, 8.0, 'low'),
(4, '2026-04-15', 90.5, 96.5, 6.0, 4.3, 15.0, 'medium'),
(5, '2026-01-15', 91.0, 96.0, 5.5, 3.5, 12.0, 'medium'),
(5, '2026-04-15', 89.0, 95.0, 7.0, 3.8, 18.0, 'medium'),
(6, '2026-01-15', 88.0, 94.0, 8.0, 3.0, 20.0, 'medium'),
(6, '2026-04-15', 85.0, 92.0, 10.0, 3.3, 25.0, 'high'),
(7, '2026-01-15', 80.0, 90.0, 12.0, 1.0, 30.0, 'high'),
(7, '2026-04-15', 78.0, 88.0, 15.0, 1.3, 35.0, 'high'),
(8, '2026-01-15', 60.0, 75.0, 48.0, 2.0, 50.0, 'high'),
(8, '2026-04-15', 55.0, 70.0, 72.0, 2.3, 60.0, 'high');

SET FOREIGN_KEY_CHECKS = 1;
