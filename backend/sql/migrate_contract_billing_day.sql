-- 合同支持自定义出账日
--
-- 背景：此前出账日固定为「账期起始日 + N 天（默认 5 天）」，且定时任务
-- 每月 1 号只跑一次。实际业务中不同租户的出账日并不统一（有的 1 号、
-- 有的 15 号），固定日期无法覆盖，漏跑一次也没有任何提示。
--
-- billing_day 语义：出账日（1-28）。NULL 表示沿用旧行为（账期 1 号出账）。
-- 上限取 28 是为了「每个月都有这一天」，29/30/31 在 2 月不存在。
--
-- 幂等：重复执行安全。

USE house_db;

DROP PROCEDURE IF EXISTS sp_add_contract_billing_day;

DELIMITER $$

CREATE PROCEDURE sp_add_contract_billing_day()
BEGIN
  IF NOT EXISTS (
    SELECT 1 FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = DATABASE()
      AND TABLE_NAME = 'contract'
      AND COLUMN_NAME = 'billing_day'
  ) THEN
    ALTER TABLE `contract`
      ADD COLUMN `billing_day` tinyint NULL
      COMMENT '出账日(1-28)，NULL 表示按账期1号出账';
  END IF;
END$$

DELIMITER ;

CALL sp_add_contract_billing_day();
DROP PROCEDURE sp_add_contract_billing_day;
