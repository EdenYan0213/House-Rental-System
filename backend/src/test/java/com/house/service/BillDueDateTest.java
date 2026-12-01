package com.house.service;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * 出账日 / 应缴截止日计算。
 *
 * <p>这段逻辑决定「账单什么时候算逾期」，算错会让不该逾期的租户被催收，
 * 或者该催的没催。因此在接入不固定出账日后，把日期计算抽成纯函数单独覆盖。
 */
@DisplayName("出账日与截止日计算")
class BillDueDateTest {

  private static final int GRACE = 5;

  @Test
  @DisplayName("未配置出账日：沿用账期起始日 + 宽限天数")
  void legacyBehaviorWhenNoBillingDay() {
    // 旧规则：11 月账期 → 11-01 + 5 天 = 11-06（历史上所有账单都是 6 号）
    LocalDate due = BillService.computeDueDate(null, LocalDate.of(2026, 11, 1), GRACE);
    assertEquals(LocalDate.of(2026, 11, 6), due);
  }

  @Test
  @DisplayName("出账日 15 号：账期 12 月 → 12-15 出账，截止 12-20")
  void billingDay15() {
    LocalDate due = BillService.computeDueDate(15, LocalDate.of(2026, 12, 1), GRACE);
    assertEquals(LocalDate.of(2026, 12, 20), due);
  }

  @Test
  @DisplayName("出账日 1 号：账期当月 1 号出账，截止当月 6 号")
  void billingDay1() {
    LocalDate due = BillService.computeDueDate(1, LocalDate.of(2026, 11, 1), GRACE);
    assertEquals(LocalDate.of(2026, 11, 6), due);
  }

  @Test
  @DisplayName("出账日 25 号：账期 11 月 → 11-25 出账，截止 11-30")
  void billingDay25() {
    LocalDate due = BillService.computeDueDate(25, LocalDate.of(2026, 11, 1), GRACE);
    assertEquals(LocalDate.of(2026, 11, 30), due);
  }

  @Test
  @DisplayName("宽限期为 0：截止日就是出账日当天")
  void zeroGrace() {
    LocalDate due = BillService.computeDueDate(15, LocalDate.of(2026, 11, 1), 0);
    assertEquals(LocalDate.of(2026, 11, 15), due);
  }

  @Test
  @DisplayName("超过 28 的出账日被夹到 28，避免 2 月无此日期")
  void oversizeBillingDayClamped() {
    // 即使数据库里存在历史脏数据（如 31），也不能让 2 月计算出错
    LocalDate due = BillService.computeDueDate(31, LocalDate.of(2027, 2, 1), 0);
    assertEquals(LocalDate.of(2027, 2, 28), due, "2 月应落到 28 号而不是抛异常");
  }

  @Test
  @DisplayName("出账日 28 号在平年与闰年的 2 月都正常出账")
  void leapYearFebruary() {
    // 2027 平年
    assertEquals(LocalDate.of(2027, 2, 28),
        BillService.computeDueDate(28, LocalDate.of(2027, 2, 1), 0));
    // 2028 闰年
    assertEquals(LocalDate.of(2028, 2, 28),
        BillService.computeDueDate(28, LocalDate.of(2028, 2, 1), 0));
  }

  @Test
  @DisplayName("出账日 0 或负数视为未配置，回退旧规则")
  void nonPositiveBillingDayFallsBack() {
    LocalDate due = BillService.computeDueDate(0, LocalDate.of(2026, 11, 1), GRACE);
    assertEquals(LocalDate.of(2026, 11, 6), due);
  }

  @Test
  @DisplayName("12 月账期 + 10 号出账日，不跨年")
  void decemberPeriod() {
    LocalDate due = BillService.computeDueDate(10, LocalDate.of(2026, 12, 1), GRACE);
    assertEquals(LocalDate.of(2026, 12, 15), due);
  }
}
