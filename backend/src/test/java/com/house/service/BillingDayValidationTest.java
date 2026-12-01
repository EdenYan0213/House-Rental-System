package com.house.service;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 出账日取值校验。
 *
 * <p>守护一个实测踩到的坑：校验最初只加在创建路径上，PUT 更新直接提交实体
 * 绕过了检查，数据库里真的写进了 billing_day=31——到了 2 月这合同就无法出账。
 * 因此把校验抽成静态方法，创建与更新两条路径共用。
 */
@DisplayName("出账日取值校验")
class BillingDayValidationTest {

  @Test
  @DisplayName("1-28 合法")
  void validRange() {
    assertEquals(1, ContractService.validateBillingDay(1));
    assertEquals(15, ContractService.validateBillingDay(15));
    assertEquals(28, ContractService.validateBillingDay(28));
  }

  @Test
  @DisplayName("null 表示未配置，原样返回")
  void nullAllowed() {
    assertNull(ContractService.validateBillingDay(null));
  }

  @Test
  @DisplayName("29-31 被拒绝（2 月没有这些日期）")
  void rejectsDaysMissingInFebruary() {
    for (int d : new int[]{29, 30, 31}) {
      IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
          () -> ContractService.validateBillingDay(d), d + " 应被拒绝");
      assertTrue(ex.getMessage().contains("1 到 28"), ex.getMessage());
    }
  }

  @Test
  @DisplayName("0 与负数被拒绝")
  void rejectsNonPositive() {
    assertThrows(IllegalArgumentException.class, () -> ContractService.validateBillingDay(0));
    assertThrows(IllegalArgumentException.class, () -> ContractService.validateBillingDay(-5));
  }
}
