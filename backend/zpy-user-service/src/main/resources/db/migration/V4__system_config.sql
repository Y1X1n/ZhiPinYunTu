-- 用户服务 V4（M7 ADM-SYS-01 / 02 / 04）：系统配置（数据字典 / 公告 / 敏感词库 / 风控规则）
-- 库：zpy；schema：user_svc
-- 说明：V1/V2/V3 已发布不可修改，本迁移只做增量新建与种子。

CREATE TABLE IF NOT EXISTS user_svc.sys_dict_items (
    id         BIGSERIAL PRIMARY KEY,
    dict_type  VARCHAR(40)  NOT NULL,
    label      VARCHAR(100) NOT NULL,
    sort_order INT          NOT NULL DEFAULT 0,
    enabled    BOOLEAN      NOT NULL DEFAULT TRUE,
    created_at TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ  NOT NULL DEFAULT now(),
    CONSTRAINT uk_dict_type_label UNIQUE (dict_type, label)
);

-- 种子：5 类字典（label 与既有表单习惯值一致，sort_order 按顺序 1..n）
INSERT INTO user_svc.sys_dict_items (dict_type, label, sort_order) VALUES
    ('job_category', '技术', 1), ('job_category', '产品', 2), ('job_category', '设计', 3),
    ('job_category', '运营', 4), ('job_category', '市场', 5), ('job_category', '销售', 6),
    ('job_category', '人事行政', 7), ('job_category', '财务', 8), ('job_category', '客服', 9),
    ('job_category', '其他', 10),
    ('industry', '互联网', 1), ('industry', '人工智能', 2), ('industry', '金融科技', 3),
    ('industry', '电子商务', 4), ('industry', '企业服务', 5), ('industry', '智能制造', 6),
    ('industry', '医疗健康', 7), ('industry', '教育', 8), ('industry', '文娱传媒', 9),
    ('industry', '物流供应链', 10), ('industry', '房地产', 11), ('industry', '其他', 12),
    ('city', '北京', 1), ('city', '上海', 2), ('city', '广州', 3), ('city', '深圳', 4),
    ('city', '杭州', 5), ('city', '成都', 6), ('city', '南京', 7), ('city', '武汉', 8),
    ('city', '西安', 9), ('city', '苏州', 10), ('city', '重庆', 11), ('city', '天津', 12),
    ('city', '长沙', 13), ('city', '郑州', 14), ('city', '青岛', 15), ('city', '厦门', 16),
    ('city', '合肥', 17),
    ('education', '不限', 1), ('education', '中专/高中', 2), ('education', '大专', 3),
    ('education', '本科', 4), ('education', '硕士', 5), ('education', '博士', 6),
    ('experience', '不限', 1), ('experience', '应届生', 2), ('experience', '1年以内', 3),
    ('experience', '1-3年', 4), ('experience', '3-5年', 5), ('experience', '5-10年', 6),
    ('experience', '10年以上', 7)
ON CONFLICT (dict_type, label) DO NOTHING;

CREATE TABLE IF NOT EXISTS user_svc.sys_announcements (
    id         BIGSERIAL PRIMARY KEY,
    title      VARCHAR(100) NOT NULL,
    content    TEXT         NOT NULL,
    type       VARCHAR(20)  NOT NULL DEFAULT 'NOTICE',
    link_url   VARCHAR(300),
    enabled    BOOLEAN      NOT NULL DEFAULT FALSE,
    sort_order INT          NOT NULL DEFAULT 0,
    start_at   TIMESTAMPTZ,
    end_at     TIMESTAMPTZ,
    created_by BIGINT,
    created_at TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ  NOT NULL DEFAULT now(),
    CONSTRAINT ck_announcements_type CHECK (type IN ('NOTICE', 'BANNER'))
);

CREATE TABLE IF NOT EXISTS user_svc.sys_sensitive_words (
    id         BIGSERIAL PRIMARY KEY,
    word       VARCHAR(50) NOT NULL CONSTRAINT uk_sensitive_words_word UNIQUE,
    category   VARCHAR(20) NOT NULL DEFAULT '违禁词',
    level      VARCHAR(10) NOT NULL DEFAULT 'MEDIUM',
    enabled    BOOLEAN     NOT NULL DEFAULT TRUE,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT ck_sensitive_words_level CHECK (level IN ('HIGH', 'MEDIUM', 'LOW'))
);

-- 种子：明显违规词（不匹配正常职位）
INSERT INTO user_svc.sys_sensitive_words (word, category, level) VALUES
    ('刷单兼职', '传销刷单', 'HIGH'),
    ('兼职刷单', '传销刷单', 'HIGH'),
    ('交押金', '违规收费', 'HIGH'),
    ('培训贷', '违规收费', 'HIGH'),
    ('日结高薪', '虚假高薪', 'MEDIUM'),
    ('躺赚', '夸大承诺', 'MEDIUM')
ON CONFLICT (word) DO NOTHING;

CREATE TABLE IF NOT EXISTS user_svc.sys_risk_config (
    config_key   VARCHAR(50)  PRIMARY KEY,
    config_value VARCHAR(200) NOT NULL,
    updated_at   TIMESTAMPTZ  NOT NULL DEFAULT now()
);

INSERT INTO user_svc.sys_risk_config (config_key, config_value) VALUES
    ('sensitive_enabled', 'true'),
    ('block_on_high', 'false')
ON CONFLICT (config_key) DO NOTHING;

COMMENT ON TABLE user_svc.sys_dict_items IS '数据字典项（5 类固定类型：职位类别/行业/城市/学历/经验）';
COMMENT ON TABLE user_svc.sys_announcements IS '平台公告（NOTICE 公告 / BANNER 横幅）';
COMMENT ON TABLE user_svc.sys_sensitive_words IS '敏感词库（职位提交发布检测，大小写不敏感匹配）';
COMMENT ON TABLE user_svc.sys_risk_config IS '风控规则配置（sensitive_enabled / block_on_high）';
