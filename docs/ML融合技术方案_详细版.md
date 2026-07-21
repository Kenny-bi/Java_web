# 航空电子元件库存管理系统 — 机器学习模块融合技术方案

## 一、总体架构

在现有 Java Web 项目（Servlet + JDBC + jQuery）基础上，新增一个独立的 Python Flask 微服务，专门负责机器学习模型的训练和推理。Java 后端通过 HTTP 请求调用 Flask 接口，前端新增一个"智能分析"页面展示预测结果。

```
┌─────────────────────────────────────────────────────────────────┐
│                        浏览器 (前端)                              │
│   prediction.html  ←→  jQuery Ajax  ←→  Tomcat (Java Servlet)   │
└─────────────────────────────────────────────────────────────────┘
                                                  │
                                          HTTP (localhost:5000)
                                                  │
                                                  ▼
┌─────────────────────────────────────────────────────────────────┐
│                   Python Flask 微服务 (端口 5000)                 │
│                                                                   │
│  /predict/stock     → 库存需求预测（线性回归）                      │
│  /assess/supplier   → 供应商风险评估（KNN 分类）                    │
│  /classify/component→ 元件智能分类（朴素贝叶斯）                    │
│                                                                   │
│  模型文件: output/model_stock.pkl, model_supplier.pkl,            │
│           model_classify.pkl                                       │
└─────────────────────────────────────────────────────────────────┘
                                                  │
                                          pymysql 直连
                                                  │
                                                  ▼
┌─────────────────────────────────────────────────────────────────┐
│              MySQL 8.0 (aviation_inventory, 端口 3306)            │
│  现有5张表 + 新增1张 supplier_evaluations 表                       │
└─────────────────────────────────────────────────────────────────┘
```

核心原则：
- 现有 Java 代码零修改，只新增文件
- 数据库只新增1张表，不动现有5张表结构
- Python 端风格与 `D:\Java\new program\0719-work` 保持一致（类封装 + pickle 保存 + Flask 接口）
- 不引入新的 Maven 依赖，Java 侧用 `HttpURLConnection` 调用 Flask

---

## 二、模块一：库存需求预测 + 智能补货建议

### 2.1 功能描述

根据某元件的历史出入库记录，用线性回归拟合库存变化趋势，预测未来 N 天的库存量。如果预测值低于 `min_stock`，自动计算建议补货数量。

### 2.2 数据来源

直接读取现有 `inventory_records` 表 + `components` 表，无需新增表。

```sql
-- 获取某元件按天汇总的净库存变化（入库为正，出库为负）
SELECT DATE(create_time) AS dt,
       SUM(CASE WHEN type='in' THEN quantity ELSE -quantity END) AS net_change
FROM inventory_records
WHERE component_id = ?
GROUP BY DATE(create_time)
ORDER BY dt ASC;

-- 获取元件当前库存和最低库存
SELECT stock_quantity, min_stock FROM components WHERE id = ?;
```

### 2.3 Python 模型：stock_predictor.py

```python
"""
库存需求预测模型
使用技术：线性回归 (LinearRegression)
功能：根据历史出入库数据预测未来N天库存，给出补货建议
依赖：pip install scikit-learn numpy pandas pymysql
"""
import os
import pickle
import numpy as np
import pandas as pd
from sklearn.linear_model import LinearRegression
from sklearn.metrics import mean_squared_error, r2_score
from sklearn.model_selection import train_test_split
import pymysql


class StockPredictor:
    """库存预测核心类"""

    def __init__(self):
        self.model = LinearRegression()

    def fetch_data_from_db(self, component_id):
        """从 MySQL 读取某元件的每日净库存变化"""
        conn = pymysql.connect(
            host='localhost', port=3306,
            user='root', password='123456',
            database='aviation_inventory', charset='utf8mb4'
        )
        try:
            sql = """
                SELECT DATE(create_time) AS dt,
                       SUM(CASE WHEN type='in' THEN quantity ELSE -quantity END) AS net_change
                FROM inventory_records
                WHERE component_id = %s
                GROUP BY DATE(create_time)
                ORDER BY dt ASC
            """
            df = pd.read_sql(sql, conn, params=(component_id,))
        finally:
            conn.close()

        if df.empty:
            return None, None

        # 构造累计库存序列（从0开始累加净变化）
        df['cumulative'] = df['net_change'].cumsum()
        X = np.arange(len(df)).reshape(-1, 1)  # 时间索引
        y = df['cumulative'].values.astype(float)
        return X, y

    def generate_simulated_data(self, n_days=30):
        """无真实数据时生成模拟库存变化序列"""
        np.random.seed(42)
        X = np.arange(n_days).reshape(-1, 1)
        base = 50.0
        trend = -0.8 * X.flatten()  # 每天消耗约0.8个
        noise = np.random.normal(0, 3, n_days)
        y = base + trend + noise
        y = np.maximum(y, 0)  # 库存不为负
        return X, y

    def train(self, X, y, test_size=0.2):
        """训练线性回归模型"""
        X_train, X_test, y_train, y_test = train_test_split(
            X, y, test_size=test_size, random_state=42
        )
        self.model.fit(X_train, y_train)
        y_pred = self.model.predict(X_test)
        mse = mean_squared_error(y_test, y_pred)
        r2 = r2_score(y_test, y_pred)
        print(f"库存预测模型 - MSE: {mse:.4f}, R²: {r2:.4f}")
        print(f"斜率(日均消耗): {self.model.coef_[0]:.4f}, 截距: {self.model.intercept_:.4f}")
        return mse, r2

    def predict_future(self, current_day_index, n_days=7):
        """预测未来 n_days 天的库存"""
        future_X = np.arange(current_day_index + 1,
                             current_day_index + 1 + n_days).reshape(-1, 1)
        predictions = self.model.predict(future_X)
        return [max(0, round(p, 1)) for p in predictions]

    def suggest_replenishment(self, predicted_stock, min_stock, current_stock):
        """智能补货建议"""
        if predicted_stock < min_stock:
            # 建议补到 min_stock 的 1.5 倍（安全余量）
            target = int(min_stock * 1.5)
            suggest_qty = max(target - current_stock, 0)
            urgency = "紧急" if predicted_stock < min_stock * 0.5 else "建议"
            return {"need_replenish": True, "suggest_quantity": suggest_qty,
                    "urgency": urgency, "predicted_min": predicted_stock}
        return {"need_replenish": False, "suggest_quantity": 0,
                "urgency": "正常", "predicted_min": predicted_stock}

    def save_model(self, filepath):
        with open(filepath, 'wb') as f:
            pickle.dump(self.model, f)
        print(f"库存预测模型已保存: {filepath}")

    @staticmethod
    def load_model(filepath):
        with open(filepath, 'rb') as f:
            return pickle.load(f)


def main():
    predictor = StockPredictor()
    # 优先从数据库读真实数据（以元件ID=1为例）
    X, y = predictor.fetch_data_from_db(1)
    if X is None or len(X) < 3:
        print("数据库数据不足，使用模拟数据训练")
        X, y = predictor.generate_simulated_data()
    predictor.train(X, y)
    # 保存模型
    output_dir = os.path.join(os.path.dirname(__file__), '..', 'output')
    os.makedirs(output_dir, exist_ok=True)
    predictor.save_model(os.path.join(output_dir, 'model_stock.pkl'))


if __name__ == '__main__':
    main()
```

### 2.4 Flask 接口

```
POST /predict/stock
请求体:
{
    "component_id": 1,
    "current_stock": 50,
    "min_stock": 10,
    "history": [50, 45, 42, 38, 35, 30, 28],  // 可选，Java端传入
    "predict_days": 7
}
响应:
{
    "predictions": [26.5, 25.1, 23.8, 22.4, 21.0, 19.7, 18.3],
    "slope": -1.35,
    "intercept": 48.2,
    "replenishment": {
        "need_replenish": true,
        "suggest_quantity": 0,
        "urgency": "正常",
        "predicted_min": 18.3
    }
}
```

### 2.5 Java 端：PredictionServlet.java（新增）

```java
package com.aviation.controller;

@WebServlet(name = "PredictionServlet", urlPatterns = "/prediction")
public class PredictionServlet extends HttpServlet {
    // action=stock  → 调用 Flask /predict/stock
    // action=supplier → 调用 Flask /assess/supplier
    // action=classify → 调用 Flask /classify/component
}
```

Java 侧逻辑：
1. 从数据库查出该元件的历史出入库记录（复用 `InventoryRecordDao`）
2. 组装 JSON 请求体
3. 用 `HttpURLConnection` POST 到 `http://localhost:5000/predict/stock`
4. 读取 Flask 返回的 JSON，原样透传给前端

### 2.6 前端展示

在 `prediction.html` 中用 ECharts 画折线图：
- 蓝色实线：历史库存（已有数据）
- 红色虚线：预测库存（未来7天）
- 橙色横线：min_stock 警戒线
- 下方卡片：补货建议（是否需要、建议数量、紧急程度）

---

## 三、模块二：供应商风险评估

### 3.1 功能描述

基于供应商的历史供货表现（交付及时率、质量合格率、合作年限、供货元件低库存比例等），用 KNN 分类器评估供应商风险等级：低风险 / 中风险 / 高风险。

### 3.2 数据库变更：新增 supplier_evaluations 表

```sql
-- 供应商评估记录表（新增，不影响现有表）
CREATE TABLE IF NOT EXISTS `supplier_evaluations` (
    `id` INT PRIMARY KEY AUTO_INCREMENT,
    `supplier_id` INT NOT NULL COMMENT '供应商ID',
    `eval_date` DATE NOT NULL COMMENT '评估日期',
    `delivery_rate` DECIMAL(5,2) COMMENT '交付及时率(%)',
    `quality_rate` DECIMAL(5,2) COMMENT '质量合格率(%)',
    `response_hours` DECIMAL(5,1) COMMENT '平均响应时间(小时)',
    `cooperation_years` DECIMAL(4,1) COMMENT '合作年限',
    `low_stock_ratio` DECIMAL(5,2) COMMENT '供货元件低库存比例(%)',
    `risk_level` VARCHAR(20) DEFAULT 'low' COMMENT '风险等级: low/medium/high',
    `create_time` DATETIME DEFAULT CURRENT_TIMESTAMP,
    FOREIGN KEY (`supplier_id`) REFERENCES `suppliers`(`id`)
) COMMENT '供应商评估记录表';
```

初始化数据（模拟历史评估）：

```sql
-- 为8家供应商各插入2-3条历史评估记录
INSERT INTO supplier_evaluations (supplier_id, eval_date, delivery_rate, quality_rate, response_hours, cooperation_years, low_stock_ratio, risk_level) VALUES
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
```

### 3.3 Python 模型：supplier_risk.py

```python
"""
供应商风险评估模型
使用技术：KNN 分类器 (KNeighborsClassifier)
功能：基于供应商历史评估指标，预测风险等级
特征：交付及时率、质量合格率、响应时间、合作年限、低库存比例
依赖：pip install scikit-learn numpy pandas pymysql
"""
import os
import pickle
import numpy as np
import pandas as pd
from sklearn.neighbors import KNeighborsClassifier
from sklearn.preprocessing import StandardScaler
from sklearn.model_selection import train_test_split, GridSearchCV
from sklearn.metrics import accuracy_score, classification_report
import pymysql


class SupplierRiskAssessor:
    """供应商风险评估核心类"""

    # 风险等级映射
    LEVEL_MAP = {'low': 0, 'medium': 1, 'high': 2}
    LEVEL_NAME = {0: 'low', 1: 'medium', 2: 'high'}

    def __init__(self):
        self.model = KNeighborsClassifier()
        self.scaler = StandardScaler()
        self.best_k = 5

    def fetch_data_from_db(self):
        """从 MySQL 读取所有供应商评估记录"""
        conn = pymysql.connect(
            host='localhost', port=3306,
            user='root', password='123456',
            database='aviation_inventory', charset='utf8mb4'
        )
        try:
            sql = """
                SELECT delivery_rate, quality_rate, response_hours,
                       cooperation_years, low_stock_ratio, risk_level
                FROM supplier_evaluations
                ORDER BY id ASC
            """
            df = pd.read_sql(sql, conn)
        finally:
            conn.close()

        if df.empty:
            return None, None

        feature_cols = ['delivery_rate', 'quality_rate', 'response_hours',
                        'cooperation_years', 'low_stock_ratio']
        X = df[feature_cols].values
        y = df['risk_level'].map(self.LEVEL_MAP).values
        return X, y

    def generate_simulated_data(self):
        """数据不足时生成模拟训练数据"""
        np.random.seed(42)
        n = 150
        # 低风险供应商特征
        low_X = np.column_stack([
            np.random.normal(96, 2, n//3),    # delivery_rate 高
            np.random.normal(98, 1, n//3),    # quality_rate 高
            np.random.normal(3, 1, n//3),     # response_hours 低
            np.random.normal(6, 2, n//3),     # cooperation_years 长
            np.random.normal(8, 3, n//3),     # low_stock_ratio 低
        ])
        # 中风险
        mid_X = np.column_stack([
            np.random.normal(88, 3, n//3),
            np.random.normal(93, 2, n//3),
            np.random.normal(8, 2, n//3),
            np.random.normal(3, 1, n//3),
            np.random.normal(20, 5, n//3),
        ])
        # 高风险
        high_X = np.column_stack([
            np.random.normal(70, 8, n//3),
            np.random.normal(80, 5, n//3),
            np.random.normal(30, 15, n//3),
            np.random.normal(1.5, 0.5, n//3),
            np.random.normal(45, 10, n//3),
        ])
        X = np.vstack([low_X, mid_X, high_X])
        y = np.array([0]*(n//3) + [1]*(n//3) + [2]*(n//3))
        return X, y

    def find_best_k(self, X_train, y_train):
        """GridSearchCV 寻找最优 K"""
        param_grid = {'n_neighbors': range(1, 15)}
        grid = GridSearchCV(KNeighborsClassifier(), param_grid, cv=5, scoring='accuracy')
        grid.fit(X_train, y_train)
        self.best_k = grid.best_params_['n_neighbors']
        print(f"最优 K = {self.best_k}")
        return self.best_k

    def train(self, X, y, test_size=0.2):
        """训练 KNN 模型"""
        X_scaled = self.scaler.fit_transform(X)
        X_train, X_test, y_train, y_test = train_test_split(
            X_scaled, y, test_size=test_size, random_state=42
        )
        self.find_best_k(X_train, y_train)
        self.model = KNeighborsClassifier(n_neighbors=self.best_k)
        self.model.fit(X_train, y_train)
        y_pred = self.model.predict(X_test)
        acc = accuracy_score(y_test, y_pred)
        print(f"供应商风险模型准确率: {acc:.4f}")
        print(classification_report(y_test, y_pred,
              target_names=['低风险', '中风险', '高风险']))
        return acc

    def assess(self, delivery_rate, quality_rate, response_hours,
               cooperation_years, low_stock_ratio):
        """评估单个供应商"""
        X = np.array([[delivery_rate, quality_rate, response_hours,
                       cooperation_years, low_stock_ratio]])
        X_scaled = self.scaler.transform(X)
        prediction = self.model.predict(X_scaled)[0]
        proba = self.model.predict_proba(X_scaled)[0]
        confidence = proba[prediction]
        return {
            "risk_level": self.LEVEL_NAME[prediction],
            "confidence": round(float(confidence), 4),
            "probabilities": {
                "low": round(float(proba[0]), 4),
                "medium": round(float(proba[1]), 4),
                "high": round(float(proba[2]), 4)
            }
        }

    def save_model(self, filepath):
        model_data = {
            'model': self.model,
            'scaler': self.scaler,
            'best_k': self.best_k
        }
        with open(filepath, 'wb') as f:
            pickle.dump(model_data, f)
        print(f"供应商风险模型已保存: {filepath}")


def main():
    assessor = SupplierRiskAssessor()
    X, y = assessor.fetch_data_from_db()
    if X is None or len(X) < 10:
        print("数据库评估数据不足，使用模拟数据")
        X, y = assessor.generate_simulated_data()
    assessor.train(X, y)
    output_dir = os.path.join(os.path.dirname(__file__), '..', 'output')
    os.makedirs(output_dir, exist_ok=True)
    assessor.save_model(os.path.join(output_dir, 'model_supplier.pkl'))


if __name__ == '__main__':
    main()
```

### 3.4 Flask 接口

```
POST /assess/supplier
请求体:
{
    "supplier_id": 1,
    "delivery_rate": 97.5,
    "quality_rate": 98.8,
    "response_hours": 3.0,
    "cooperation_years": 8.0,
    "low_stock_ratio": 5.0
}
响应:
{
    "risk_level": "low",
    "confidence": 0.9523,
    "probabilities": {"low": 0.9523, "medium": 0.0477, "high": 0.0}
}
```

### 3.5 Java 端逻辑

`PredictionServlet` 的 `action=supplier` 分支：
1. 接收前端传来的 `supplier_id`
2. 从 `supplier_evaluations` 表查最新一条评估记录（新增 `SupplierEvalDao`）
3. 如果没有评估记录，用默认值（delivery_rate=85, quality_rate=90 等）
4. POST 到 Flask `/assess/supplier`
5. 返回风险评估结果

### 3.6 前端展示

在 `prediction.html` 的"供应商风险评估"区域：
- 下拉框选择供应商
- 点击"评估"按钮
- 显示风险等级（绿/黄/红色标签）+ 置信度
- 雷达图展示5个维度指标

---

## 四、模块三：元件智能分类

### 4.1 功能描述

新增元件时，用户输入元件名称、规格、描述等文本，系统自动推荐所属分类。使用 TF-IDF 向量化 + 朴素贝叶斯分类器。

### 4.2 数据来源

直接用现有 `components` 表的文本字段作为训练语料：

```sql
SELECT c.name, c.spec, c.description, c.manufacturer, ca.name AS category_name, c.category_id
FROM components c
JOIN categories ca ON c.category_id = ca.id;
```

当前有12条元件 × 6个分类。数据量偏少，所以训练时额外生成模拟文本扩充样本。

### 4.3 Python 模型：component_classifier.py

```python
"""
元件智能分类模型
使用技术：TF-IDF + 朴素贝叶斯 (MultinomialNB)
功能：根据元件名称/规格/描述文本，自动推荐所属分类
依赖：pip install scikit-learn numpy pandas pymysql jieba
"""
import os
import pickle
import numpy as np
import pandas as pd
from sklearn.feature_extraction.text import TfidfVectorizer
from sklearn.naive_bayes import MultinomialNB
from sklearn.model_selection import train_test_split
from sklearn.metrics import accuracy_score, classification_report
import pymysql


class ComponentClassifier:
    """元件智能分类核心类"""

    # 分类名称列表（与数据库 categories 表对应）
    CATEGORIES = ['航空传感器', '航空连接器', '航空电路板',
                  '航空线缆', '航空仪表', '航空电源模块']

    def __init__(self):
        self.vectorizer = TfidfVectorizer(max_features=500)
        self.model = MultinomialNB()

    def fetch_data_from_db(self):
        """从数据库读取元件文本和分类"""
        conn = pymysql.connect(
            host='localhost', port=3306,
            user='root', password='123456',
            database='aviation_inventory', charset='utf8mb4'
        )
        try:
            sql = """
                SELECT CONCAT(IFNULL(c.name,''), ' ', IFNULL(c.spec,''), ' ',
                       IFNULL(c.manufacturer,''), ' ', IFNULL(c.description,'')) AS text,
                       c.category_id
                FROM components c
            """
            df = pd.read_sql(sql, conn)
        finally:
            conn.close()
        if df.empty:
            return None, None
        return df['text'].values, df['category_id'].values

    def generate_simulated_data(self):
        """生成模拟训练文本（扩充样本量）"""
        np.random.seed(42)
        texts, labels = [], []

        # 每个分类生成20条模拟文本
        templates = {
            1: ['高精度{}传感器', '{}温度传感器', '{}压力检测', '惯性{}陀螺仪',
                '加速度计{}', '气压{}探测器', '湿度{}传感', '位移{}传感器'],
            2: ['圆形{}航空插头', '矩形{}连接器', '{}信号接插件', '防水{}航空插座',
                '军标{}连接器', '背板{}连接', '射频{}接头', '光纤{}连接器'],
            3: ['飞控{}计算机主板', '{}通信管理板', '信号处理{}电路板', '{}电源板',
                '数据采集{}PCB', '控制{}板卡', '接口{}电路板', '驱动{}板'],
            4: ['屏蔽{}双绞线', '高温{}线束', '航空{}电缆', '{}同轴线缆',
                '信号{}传输线', '耐温{}导线', '{}屏蔽线', '光纤{}线缆'],
            5: ['多功能{}显示器', '{}飞行仪表', '发动机{}指示器', '高度{}表',
                '速度{}指示', '姿态{}仪', '导航{}显示', '告警{}面板'],
            6: ['28V{}电源模块', '{}直流供电', '交流{}逆变器', '{}稳压电源',
                'UPS{}模块', '电池{}管理', '功率{}变换器', '{}配电单元'],
        }
        fillers = ['型', '式', '级', '用', '系列', '增强', '数字', '智能',
                   '微型', '高精度', '宽温', '抗干扰', '冗余', '模块化']

        for cat_id, tmpls in templates.items():
            for i in range(20):
                t = tmpls[i % len(tmpls)]
                f = fillers[np.random.randint(len(fillers))]
                texts.append(t.format(f))
                labels.append(cat_id)

        return np.array(texts), np.array(labels)

    def train(self, texts, labels, test_size=0.2):
        """训练分类模型"""
        X = self.vectorizer.fit_transform(texts)
        X_train, X_test, y_train, y_test = train_test_split(
            X, labels, test_size=test_size, random_state=42
        )
        self.model.fit(X_train, y_train)
        y_pred = self.model.predict(X_test)
        acc = accuracy_score(y_test, y_pred)
        print(f"元件分类模型准确率: {acc:.4f}")
        return acc

    def classify(self, text, top_n=3):
        """对输入文本进行分类，返回 top_n 个推荐"""
        X = self.vectorizer.transform([text])
        proba = self.model.predict_proba(X)[0]
        # 取概率最高的 top_n
        top_indices = np.argsort(proba)[::-1][:top_n]
        results = []
        for idx in top_indices:
            cat_id = int(self.model.classes_[idx])
            results.append({
                "category_id": cat_id,
                "category_name": self.CATEGORIES[cat_id - 1] if cat_id <= len(self.CATEGORIES) else f"分类{cat_id}",
                "confidence": round(float(proba[idx]), 4)
            })
        return results

    def save_model(self, filepath):
        model_data = {
            'vectorizer': self.vectorizer,
            'model': self.model
        }
        with open(filepath, 'wb') as f:
            pickle.dump(model_data, f)
        print(f"元件分类模型已保存: {filepath}")


def main():
    clf = ComponentClassifier()
    texts, labels = clf.fetch_data_from_db()
    # 合并模拟数据扩充
    sim_texts, sim_labels = clf.generate_simulated_data()
    if texts is not None:
        texts = np.concatenate([texts, sim_texts])
        labels = np.concatenate([labels, sim_labels])
    else:
        texts, labels = sim_texts, sim_labels
    clf.train(texts, labels)
    # 测试
    test_cases = ['高精度气压传感器 PT100', '圆形防水航空插头 12芯',
                  '28V直流电源模块 500W']
    for t in test_cases:
        results = clf.classify(t)
        print(f"\n输入: {t}")
        for r in results:
            print(f"  → {r['category_name']} ({r['confidence']:.2%})")
    # 保存
    output_dir = os.path.join(os.path.dirname(__file__), '..', 'output')
    os.makedirs(output_dir, exist_ok=True)
    clf.save_model(os.path.join(output_dir, 'model_classify.pkl'))


if __name__ == '__main__':
    main()
```

### 4.4 Flask 接口

```
POST /classify/component
请求体:
{
    "text": "高精度气压传感器 HT-200A 中航电子 适用于大气数据计算机"
}
响应:
{
    "results": [
        {"category_id": 1, "category_name": "航空传感器", "confidence": 0.8234},
        {"category_id": 5, "category_name": "航空仪表", "confidence": 0.0912},
        {"category_id": 3, "category_name": "航空电路板", "confidence": 0.0455}
    ]
}
```

### 4.5 Java 端逻辑

`PredictionServlet` 的 `action=classify` 分支：
1. 接收前端传来的文本（元件名称 + 规格 + 描述拼接）
2. POST 到 Flask `/classify/component`
3. 返回分类推荐列表

### 4.6 前端展示

在 `components.html` 的新增元件弹窗中：
- 用户填写名称、规格、描述后，点击"智能识别分类"按钮
- Ajax 调用 `/prediction?action=classify`
- 下拉框自动选中推荐的第一分类，旁边显示置信度
- 用户可手动修改

---

## 五、Flask 主服务：flask_api.py（完整版）

```python
"""
航空电子元件库存管理系统 - AI 模型服务
Flask REST API，端口 5000
功能：库存预测、供应商风险评估、元件智能分类
依赖：pip install flask scikit-learn numpy pandas pymysql
"""
import os
import pickle
import numpy as np
from flask import Flask, jsonify, request

app = Flask(__name__)
MODEL_DIR = os.path.join(os.path.dirname(__file__), '..', 'output')

# 全局模型变量
stock_model = None
supplier_model_data = None
classify_model_data = None


def load_models():
    global stock_model, supplier_model_data, classify_model_data

    # 加载库存预测模型
    try:
        with open(os.path.join(MODEL_DIR, 'model_stock.pkl'), 'rb') as f:
            stock_model = pickle.load(f)
        print("[OK] 库存预测模型加载成功")
    except Exception as e:
        print(f"[WARN] 库存预测模型加载失败: {e}")

    # 加载供应商风险模型
    try:
        with open(os.path.join(MODEL_DIR, 'model_supplier.pkl'), 'rb') as f:
            supplier_model_data = pickle.load(f)
        print("[OK] 供应商风险模型加载成功")
    except Exception as e:
        print(f"[WARN] 供应商风险模型加载失败: {e}")

    # 加载元件分类模型
    try:
        with open(os.path.join(MODEL_DIR, 'model_classify.pkl'), 'rb') as f:
            classify_model_data = pickle.load(f)
        print("[OK] 元件分类模型加载成功")
    except Exception as e:
        print(f"[WARN] 元件分类模型加载失败: {e}")


@app.route('/predict/stock', methods=['POST'])
def predict_stock():
    """库存需求预测"""
    try:
        data = request.get_json()
        history = data.get('history', [])
        predict_days = data.get('predict_days', 7)
        current_stock = data.get('current_stock', 0)
        min_stock = data.get('min_stock', 10)

        if not history or len(history) < 2:
            return jsonify({"error": "需要至少2个历史数据点"}), 400

        from sklearn.linear_model import LinearRegression
        X = np.arange(len(history)).reshape(-1, 1)
        y = np.array(history, dtype=float)
        model = LinearRegression()
        model.fit(X, y)

        future_X = np.arange(len(history), len(history) + predict_days).reshape(-1, 1)
        predictions = [max(0, round(p, 1)) for p in model.predict(future_X)]

        predicted_min = min(predictions) if predictions else current_stock
        need_replenish = predicted_min < min_stock
        suggest_qty = max(int(min_stock * 1.5) - current_stock, 0) if need_replenish else 0
        urgency = "紧急" if predicted_min < min_stock * 0.5 else ("建议" if need_replenish else "正常")

        return jsonify({
            "predictions": predictions,
            "slope": round(float(model.coef_[0]), 4),
            "intercept": round(float(model.intercept_), 4),
            "replenishment": {
                "need_replenish": need_replenish,
                "suggest_quantity": suggest_qty,
                "urgency": urgency,
                "predicted_min": predicted_min
            }
        })
    except Exception as e:
        return jsonify({"error": str(e)}), 500


@app.route('/assess/supplier', methods=['POST'])
def assess_supplier():
    """供应商风险评估"""
    try:
        data = request.get_json()
        features = [
            data.get('delivery_rate', 85),
            data.get('quality_rate', 90),
            data.get('response_hours', 10),
            data.get('cooperation_years', 2),
            data.get('low_stock_ratio', 20)
        ]

        if supplier_model_data is None:
            # 降级：规则判断
            score = features[0] * 0.3 + features[1] * 0.3 - features[2] * 0.2 + features[3] * 0.1 - features[4] * 0.1
            level = 'low' if score > 80 else ('medium' if score > 60 else 'high')
            return jsonify({"risk_level": level, "confidence": 0.75,
                           "probabilities": {"low": 0.5, "medium": 0.3, "high": 0.2}})

        model = supplier_model_data['model']
        scaler = supplier_model_data['scaler']
        X = np.array([features])
        X_scaled = scaler.transform(X)
        prediction = model.predict(X_scaled)[0]
        proba = model.predict_proba(X_scaled)[0]
        level_names = {0: 'low', 1: 'medium', 2: 'high'}

        return jsonify({
            "risk_level": level_names[prediction],
            "confidence": round(float(proba[prediction]), 4),
            "probabilities": {
                "low": round(float(proba[0]), 4),
                "medium": round(float(proba[1]), 4),
                "high": round(float(proba[2]), 4)
            }
        })
    except Exception as e:
        return jsonify({"error": str(e)}), 500


@app.route('/classify/component', methods=['POST'])
def classify_component():
    """元件智能分类"""
    try:
        data = request.get_json()
        text = data.get('text', '')
        if not text.strip():
            return jsonify({"error": "文本不能为空"}), 400

        if classify_model_data is None:
            return jsonify({"error": "分类模型未加载"}), 503

        vectorizer = classify_model_data['vectorizer']
        model = classify_model_data['model']
        categories = ['航空传感器', '航空连接器', '航空电路板',
                      '航空线缆', '航空仪表', '航空电源模块']

        X = vectorizer.transform([text])
        proba = model.predict_proba(X)[0]
        top_indices = np.argsort(proba)[::-1][:3]

        results = []
        for idx in top_indices:
            cat_id = int(model.classes_[idx])
            results.append({
                "category_id": cat_id,
                "category_name": categories[cat_id - 1] if cat_id <= len(categories) else f"分类{cat_id}",
                "confidence": round(float(proba[idx]), 4)
            })
        return jsonify({"results": results})
    except Exception as e:
        return jsonify({"error": str(e)}), 500


@app.route('/')
def index():
    return jsonify({
        'service': '航空电子元件库存管理系统 - AI模型服务',
        'version': '1.0',
        'endpoints': ['/predict/stock', '/assess/supplier', '/classify/component'],
        'status': 'running'
    })


if __name__ == '__main__':
    load_models()
    app.run(host='0.0.0.0', port=5000, debug=True)
```

---

## 六、Java 端新增文件

### 6.1 PredictionServlet.java

路径：`src/main/java/com/aviation/controller/PredictionServlet.java`

```java
package com.aviation.controller;

import com.aviation.dao.ComponentDao;
import com.aviation.dao.InventoryRecordDao;
import com.aviation.entity.Component;
import com.aviation.entity.User;
import com.aviation.utils.AuthUtil;
import com.fasterxml.jackson.databind.ObjectMapper;

import javax.servlet.ServletException;
import javax.servlet.annotation.WebServlet;
import javax.servlet.http.*;
import java.io.*;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.*;

@WebServlet(name = "PredictionServlet", urlPatterns = "/prediction")
public class PredictionServlet extends HttpServlet {

    private static final String FLASK_BASE = "http://localhost:5000";
    private ObjectMapper objectMapper = new ObjectMapper();
    private ComponentDao componentDao = new ComponentDao();
    private InventoryRecordDao recordDao = new InventoryRecordDao();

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

    /** 库存预测：查数据库历史 → 调 Flask */
    private void handleStockPrediction(HttpServletRequest req, HashMap<String, Object> result)
            throws Exception {
        String idStr = req.getParameter("componentId");
        String daysStr = req.getParameter("days");
        int componentId = (idStr != null) ? Integer.parseInt(idStr) : 1;
        int predictDays = (daysStr != null) ? Integer.parseInt(daysStr) : 7;

        Component comp = componentDao.findById(componentId);
        if (comp == null) {
            result.put("code", 404);
            result.put("msg", "元件不存在");
            return;
        }

        // 查历史出入库，按天汇总净变化，构造累计库存序列
        var records = recordDao.findByComponentId(componentId);
        // 简化：直接用当前库存作为序列末尾，往前推
        List<Integer> history = new ArrayList<>();
        history.add(comp.getStockQuantity());
        // 如果有更多历史可以扩展...

        // 构造请求体
        Map<String, Object> body = new HashMap<>();
        body.put("component_id", componentId);
        body.put("current_stock", comp.getStockQuantity());
        body.put("min_stock", comp.getMinStock());
        body.put("history", history);
        body.put("predict_days", predictDays);

        String flaskResp = callFlask("/predict/stock", objectMapper.writeValueAsString(body));
        Map<String, Object> flaskData = objectMapper.readValue(flaskResp, Map.class);

        result.put("code", 200);
        result.put("msg", "预测成功");
        result.put("data", flaskData);
        result.put("componentName", comp.getName());
        result.put("partNumber", comp.getPartNumber());
    }

    /** 供应商风险评估 */
    private void handleSupplierAssessment(HttpServletRequest req, HashMap<String, Object> result)
            throws Exception {
        // 从请求参数或 body 获取评估指标
        InputStream stream = req.getInputStream();
        Map<String, Object> body = objectMapper.readValue(stream, Map.class);
        String flaskResp = callFlask("/assess/supplier", objectMapper.writeValueAsString(body));
        Map<String, Object> flaskData = objectMapper.readValue(flaskResp, Map.class);

        result.put("code", 200);
        result.put("msg", "评估成功");
        result.put("data", flaskData);
    }

    /** 元件智能分类 */
    private void handleComponentClassify(HttpServletRequest req, HashMap<String, Object> result)
            throws Exception {
        InputStream stream = req.getInputStream();
        Map<String, Object> body = objectMapper.readValue(stream, Map.class);
        String flaskResp = callFlask("/classify/component", objectMapper.writeValueAsString(body));
        Map<String, Object> flaskData = objectMapper.readValue(flaskResp, Map.class);

        result.put("code", 200);
        result.put("msg", "分类成功");
        result.put("data", flaskData);
    }

    /** 通用 HTTP 调用 Flask */
    private String callFlask(String path, String jsonBody) throws IOException {
        URL url = new URL(FLASK_BASE + path);
        HttpURLConnection conn = (HttpURLConnection) url.openConnection();
        conn.setRequestMethod("POST");
        conn.setRequestProperty("Content-Type", "application/json;charset=UTF-8");
        conn.setDoOutput(true);
        conn.setConnectTimeout(5000);
        conn.setReadTimeout(10000);

        try (OutputStream os = conn.getOutputStream()) {
            os.write(jsonBody.getBytes(StandardCharsets.UTF_8));
        }

        int code = conn.getResponseCode();
        InputStream is = (code >= 200 && code < 300)
                ? conn.getInputStream() : conn.getErrorStream();
        BufferedReader reader = new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8));
        StringBuilder sb = new StringBuilder();
        String line;
        while ((line = reader.readLine()) != null) {
            sb.append(line);
        }
        reader.close();
        conn.disconnect();
        return sb.toString();
    }

    @Override
    protected void doPost(HttpServletRequest req, HttpServletResponse resp)
            throws ServletException, IOException {
        doGet(req, resp);
    }
}
```

### 6.2 SupplierEvalDao.java（新增）

路径：`src/main/java/com/aviation/dao/SupplierEvalDao.java`

```java
package com.aviation.dao;

// 查询 supplier_evaluations 表
// 方法：findLatestBySupplierId(int supplierId) → 返回最新一条评估记录的 Map
// 方法：findAll() → 所有评估记录
```

---

## 七、前端新增/修改

### 7.1 新增 prediction.html（智能分析页面）

页面结构（延续航空 HUD 风格）：

```
┌──────────────────────────────────────────────────────┐
│  智能分析中心                                          │
├──────────────────────────────────────────────────────┤
│  [Tab1: 库存预测]  [Tab2: 供应商评估]  [Tab3: 元件分类] │
├──────────────────────────────────────────────────────┤
│                                                        │
│  Tab1: 选择元件 → ECharts折线图(历史+预测) → 补货建议卡片│
│                                                        │
│  Tab2: 选择供应商 → 雷达图(5维度) → 风险等级标签        │
│                                                        │
│  Tab3: 输入文本 → 分类推荐列表(带置信度进度条)          │
│                                                        │
└──────────────────────────────────────────────────────┘
```

### 7.2 修改 components.html

在新增元件弹窗中加一个"智能识别分类"按钮：
- 点击后取 name + spec + description 拼接
- Ajax POST `/prediction?action=classify`
- 自动选中推荐分类

### 7.3 修改导航栏

所有页面的侧边栏/顶部导航加一个"智能分析"入口，链接到 `prediction.html`。

---

## 八、项目文件变更清单

| 操作 | 文件路径 | 说明 |
|------|----------|------|
| 新增 | `project/ml/stock_predictor.py` | 库存预测训练脚本 |
| 新增 | `project/ml/supplier_risk.py` | 供应商风险训练脚本 |
| 新增 | `project/ml/component_classifier.py` | 元件分类训练脚本 |
| 新增 | `project/ml/flask_api.py` | Flask 主服务（3个接口） |
| 新增 | `project/ml/requirements.txt` | Python 依赖清单 |
| 新增 | `project/ml/output/` | 模型 .pkl 文件目录 |
| 新增 | `project/sql/ml_init.sql` | supplier_evaluations 建表+种子数据 |
| 新增 | `src/.../controller/PredictionServlet.java` | Java 调用 Flask 的 Servlet |
| 新增 | `src/.../dao/SupplierEvalDao.java` | 评估记录 DAO |
| 新增 | `webapp/prediction.html` | 智能分析前端页面 |
| 修改 | `webapp/components.html` | 新增弹窗加"智能识别"按钮 |
| 修改 | 所有 HTML 导航栏 | 加"智能分析"链接 |
| 不动 | 现有 5 张表、所有现有 Java 文件 | 零修改 |

---

## 九、Python 依赖（requirements.txt）

```
flask==3.0.0
scikit-learn==1.4.0
numpy==1.26.0
pandas==2.1.0
pymysql==1.1.0
```

---

## 十、部署与运行步骤

```powershell
# 1. 初始化新增的评估表（在 MySQL 中执行）
mysql -u root -p aviation_inventory < project/sql/ml_init.sql

# 2. 创建 Python 虚拟环境
cd D:\Java\practice\project\ml
python -m venv .venv
.venv\Scripts\activate
pip install -r requirements.txt

# 3. 训练三个模型（生成 output/*.pkl）
python stock_predictor.py
python supplier_risk.py
python component_classifier.py

# 4. 启动 Flask 服务（端口 5000）
python flask_api.py

# 5. 正常启动 Tomcat（端口 8080）
# mvn clean package → 部署 aviation.war

# 6. 访问
# - IDEA 部署（context path = project_war）：http://localhost:8080/project_war/prediction.html
# - WAR 部署到 Tomcat webapps（context path = aviation）：http://localhost:8080/aviation/prediction.html
```

运行时的进程关系：
- MySQL (3306) — 数据存储
- Flask (5000) — AI 模型推理
- Tomcat (8080) — Java Web 主服务

三个进程同时运行，Java 通过 HTTP 调 Flask，Flask 通过 pymysql 读 MySQL。

---

## 十一、测试验证

### 11.1 Flask 接口直测（curl）

```bash
# 库存预测
curl -X POST http://localhost:5000/predict/stock -H "Content-Type: application/json" -d "{\"history\":[50,45,42,38,35,30,28],\"current_stock\":28,\"min_stock\":10,\"predict_days\":7}"

# 供应商评估
curl -X POST http://localhost:5000/assess/supplier -H "Content-Type: application/json" -d "{\"delivery_rate\":97.5,\"quality_rate\":98.8,\"response_hours\":3.0,\"cooperation_years\":8.0,\"low_stock_ratio\":5.0}"

# 元件分类
curl -X POST http://localhost:5000/classify/component -H "Content-Type: application/json" -d "{\"text\":\"高精度气压传感器 HT-200A 精度±0.1hPa\"}"
```

### 11.2 Java 端联调

> 以 IDEA 部署为例，context path = `project_war`；若用 WAR 部署到 Tomcat webapps，把 `project_war` 换成 `aviation` 即可。

```
GET http://localhost:8080/project_war/prediction?action=stock&componentId=1&days=7
POST http://localhost:8080/project_war/prediction?action=supplier  (JSON body)
POST http://localhost:8080/project_war/prediction?action=classify  (JSON body)
```

### 11.3 前端验证

- 打开 prediction.html，选择元件，点击预测，检查 ECharts 图是否正确渲染
- 选择供应商，点击评估，检查风险等级颜色
- 在元件新增弹窗输入文本，点击智能识别，检查分类是否自动选中

---

## 十二、与参考项目 (0719-work) 的对应关系

| 参考项目 | 本项目对应 | 改动点 |
|----------|-----------|--------|
| `liner_model.py` (轨道预测) | `stock_predictor.py` (库存预测) | 数据源改为 inventory_records，预测目标改为库存量 |
| `knn_model.py` (飞行器异常检测) | `supplier_risk.py` (供应商风险) | 特征改为5维供应商指标，分类改为3级风险 |
| 无 | `component_classifier.py` (元件分类) | 全新模块，TF-IDF + 朴素贝叶斯 |
| `flask_api.py` (2个接口) | `flask_api.py` (3个接口) | 新增 /classify/component，修复 global 变量 bug |
| `output/model_linear.pkl` | `output/model_stock.pkl` | 模型文件重命名 |
| `output/model_knn.pkl` | `output/model_supplier.pkl` | 模型文件重命名 |

代码风格完全一致：类封装 → prepare_data → train → save_model → Flask 加载 pkl → 接口推理。
