package com.house.ai;

import com.house.model.Bill;
import com.house.model.Contract;
import com.house.model.RepairOrder;
import com.house.model.Tenant;
import com.house.repo.BillRepository;
import com.house.repo.BuildingRepository;
import com.house.repo.ContractRepository;
import com.house.repo.MeterReadingRepository;
import com.house.repo.RepairOrderRepository;
import com.house.repo.RoomRepository;
import com.house.service.MeterReadingBatchService;
import com.house.service.SmsService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

/**
 * 新增的两个查询意图：查欠费、查报修进度。
 *
 * <p>这两个能力不涉及写库，判断逻辑全在 Java 里（模型只负责把话转成
 * tenantName/roomNumber），因此可以直接单测，不必真调用模型。
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
@DisplayName("AI 查欠费 / 查报修")
class AiQueryHandlersTest {

  @Mock private AiAssistantProperties properties;
  @Mock private AiEntityResolver resolver;
  @Mock private RoomRepository roomRepository;
  @Mock private BuildingRepository buildingRepository;
  @Mock private ContractRepository contractRepository;
  @Mock private BillRepository billRepository;
  @Mock private MeterReadingRepository meterReadingRepository;
  @Mock private RepairOrderRepository repairOrderRepository;
  @Mock private MeterReadingBatchService meterReadingBatchService;
  @Mock private SmsService smsService;

  private AiIntentHandlers handlers;

  @BeforeEach
  void setUp() {
    handlers = new AiIntentHandlers(properties, resolver, roomRepository, buildingRepository,
        contractRepository, billRepository, meterReadingRepository, repairOrderRepository,
        meterReadingBatchService, smsService);

    // resolver 在单测里用打桩实现：这些方法本身就是极薄的取值包装
    when(resolver.getText(anyMap(), anyString())).thenAnswer(inv -> {
      Map<String, Object> m = inv.getArgument(0);
      Object v = m == null ? null : m.get(inv.getArgument(1));
      return v == null ? "" : String.valueOf(v);
    });
    when(resolver.safe(anyString())).thenAnswer(inv -> {
      String v = inv.getArgument(0);
      return v == null ? "" : v;
    });
    when(resolver.hasText(anyString())).thenAnswer(inv -> {
      String v = inv.getArgument(0);
      return v != null && !v.isBlank();
    });
  }

  @SuppressWarnings("unchecked")
  private static Map<String, Object> anyMap() {
    return (Map<String, Object>) org.mockito.ArgumentMatchers.<Map<String, Object>>any();
  }

  private Tenant tenant(long id, String name) {
    Tenant t = new Tenant();
    t.setId(id);
    t.setName(name);
    t.setPhone("13800000000");
    return t;
  }

  private Contract contract(long id, long tenantId) {
    Contract c = new Contract();
    c.setId(id);
    c.setTenantId(tenantId);
    return c;
  }

  private Bill bill(String month, double amount, String status, LocalDate due) {
    Bill b = new Bill();
    b.setBillMonth(month);
    b.setTotalAmount(amount);
    b.setStatus(status);
    b.setDueDate(due);
    return b;
  }

  @Test
  @DisplayName("欠费：汇总未结清账单并标出逾期天数")
  void arrearsAggregatesOutstandingBills() {
    when(resolver.resolveTenantCandidates("冯阳辉")).thenReturn(List.of(tenant(9, "冯阳辉")));
    when(contractRepository.findByTenantId(9L)).thenReturn(List.of(contract(100, 9)));

    LocalDate overdueDue = LocalDate.now().minusDays(10);
    when(billRepository.findByContractId(100L)).thenReturn(List.of(
        bill("2026-09", 2000.0, "PENDING", overdueDue),
        bill("2026-10", 1500.0, "PARTIAL", LocalDate.now().plusDays(10)),
        // 已支付与作废不计入欠费
        bill("2026-08", 3000.0, "PAID", LocalDate.now().minusDays(40)),
        bill("2026-07", 999.0, "VOID", LocalDate.now().minusDays(70))
    ));

    AiAssistantResponse res = handlers.queryArrears(Map.of("tenant_name", "冯阳辉"));

    assertEquals("QUERY_ARREARS", res.getIntent());
    assertTrue(res.isSuccess(), "有欠费属于正常查询结果，不应标失败");
    assertTrue(res.getMessage().contains("2 笔"), "只统计未结清的 2 笔：" + res.getMessage());
    assertTrue(res.getMessage().contains("3500.00"), "合计应为 3500：" + res.getMessage());
    assertTrue(res.getMessage().contains("逾期"), "应提示存在逾期：" + res.getMessage());
    assertFalse(res.getMessage().contains("3000.00"), "已支付账单不应计入");
  }

  @Test
  @DisplayName("欠费：没有未结清账单时明确说「没有欠费」")
  void arrearsWhenAllPaid() {
    when(resolver.resolveTenantCandidates("张三")).thenReturn(List.of(tenant(1, "张三")));
    when(contractRepository.findByTenantId(1L)).thenReturn(List.of(contract(10, 1)));
    when(billRepository.findByContractId(10L)).thenReturn(List.of(
        bill("2026-09", 2000.0, "PAID", LocalDate.now().minusDays(20))
    ));

    AiAssistantResponse res = handlers.queryArrears(Map.of("tenant_name", "张三"));

    assertTrue(res.isSuccess());
    assertTrue(res.getMessage().contains("没有未结清"), res.getMessage());
  }

  @Test
  @DisplayName("欠费：未找到租户时给出可读提示")
  void arrearsTenantNotFound() {
    when(resolver.resolveTenantCandidates("不存在")).thenReturn(List.of());

    AiAssistantResponse res = handlers.queryArrears(Map.of("tenant_name", "不存在"));

    assertFalse(res.isSuccess());
    assertTrue(res.getMessage().contains("未找到"), res.getMessage());
  }

  @Test
  @DisplayName("欠费：缺租户名时要求补充")
  void arrearsMissingName() {
    AiAssistantResponse res = handlers.queryArrears(Map.of());

    assertFalse(res.isSuccess());
    assertTrue(res.getMessage().contains("缺少租户姓名"), res.getMessage());
  }

  @Test
  @DisplayName("报修：按租户列出工单与中文状态")
  void repairStatusByTenant() {
    when(resolver.resolveTenantCandidates("李娜")).thenReturn(List.of(tenant(2, "李娜")));

    RepairOrder order = new RepairOrder();
    order.setFaultType("水电");
    order.setStatus("processing");
    order.setDescription("厨房水龙头漏水");
    order.setCreatedAt(LocalDateTime.now().minusDays(2));
    when(repairOrderRepository.findByTenantIdOrderByCreatedAtDesc(2L)).thenReturn(List.of(order));

    AiAssistantResponse res = handlers.queryRepairStatus(Map.of("tenant_name", "李娜"));

    assertEquals("QUERY_REPAIR_STATUS", res.getIntent());
    assertTrue(res.isSuccess());
    assertTrue(res.getMessage().contains("维修中"), "状态应翻译成中文：" + res.getMessage());
    assertTrue(res.getMessage().contains("水电"), res.getMessage());
  }

  @Test
  @DisplayName("报修：没有工单时说「暂无报修记录」")
  void repairStatusEmpty() {
    when(resolver.resolveTenantCandidates("王五")).thenReturn(List.of(tenant(3, "王五")));
    when(repairOrderRepository.findByTenantIdOrderByCreatedAtDesc(3L)).thenReturn(List.of());

    AiAssistantResponse res = handlers.queryRepairStatus(Map.of("tenant_name", "王五"));

    assertTrue(res.isSuccess());
    assertTrue(res.getMessage().contains("暂无报修"), res.getMessage());
  }

  @Test
  @DisplayName("报修：既没租户也没房间号时要求补充")
  void repairStatusMissingArgs() {
    AiAssistantResponse res = handlers.queryRepairStatus(Map.of());

    assertFalse(res.isSuccess());
    assertTrue(res.getMessage().contains("租户姓名或房间号"), res.getMessage());
  }
}
