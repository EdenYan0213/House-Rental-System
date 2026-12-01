package com.house.service;

import com.house.dto.BillGenerationResult;
import com.house.model.*;
import com.house.repo.*;
import com.house.model.Tenant;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.List;
import java.util.Optional;

@Service
public class BillService {

  private static final Logger log = LoggerFactory.getLogger(BillService.class);

  /** 账单应缴宽限天数：账期起始日 + N 天 = 应缴截止日。 */
  @org.springframework.beans.factory.annotation.Value("${app.billing.grace-days:5}")
  private int billingGraceDays;

  private final ContractRepository contractRepository;
  private final MeterReadingRepository meterReadingRepository;
  private final FeeItemRepository feeItemRepository;
  private final BillRepository billRepository;
  private final BillDetailRepository billDetailRepository;
  private final RoomService roomService;
  private final TenantService tenantService;
  private final BuildingRepository buildingRepository;
  private final RoomRepository roomRepository;
  private final SystemMessageRepository systemMessageRepository;

  public BillService(ContractRepository contractRepository, MeterReadingRepository meterReadingRepository,
      FeeItemRepository feeItemRepository, BillRepository billRepository, BillDetailRepository billDetailRepository,
      RoomService roomService, TenantService tenantService, BuildingRepository buildingRepository,
      RoomRepository roomRepository,
      SystemMessageRepository systemMessageRepository) {
    this.contractRepository = contractRepository;
    this.meterReadingRepository = meterReadingRepository;
    this.feeItemRepository = feeItemRepository;
    this.billRepository = billRepository;
    this.billDetailRepository = billDetailRepository;
    this.roomService = roomService;
    this.tenantService = tenantService;
    this.buildingRepository = buildingRepository;
    this.roomRepository = roomRepository;
    this.systemMessageRepository = systemMessageRepository;
  }

  // 每月1号凌晨1点执行（示例）
  @Scheduled(cron = "0 0 1 1 * ?")
  @Transactional
  public void generateMonthlyBills() {
    YearMonth lastMonth = YearMonth.now().minusMonths(1);
    LocalDate start = lastMonth.atDay(1);
    LocalDate end = lastMonth.atEndOfMonth();
    String billMonth = lastMonth.toString(); // yyyy-MM

    // 只处理未配置出账日的合同：配置了 billingDay 的走 generateBillsByBillingDay 每日扫描。
    // 否则 billingDay=1 的合同会被两个任务各生成一次（一个上月账期、一个当月账期），语义冲突。
    List<Contract> legacy = contractRepository.findByStatusIn(ContractStatus.ACTIVE_RAW_VALUES)
        .stream()
        .filter(c -> c.getBillingDay() == null)
        .toList();

    for (Contract c : legacy) {
      try {
        createBillForContract(c, start, end, billMonth);
      } catch (Exception e) {
        // 单份合同失败不影响其余合同，但必须留日志
        log.warn("账单生成失败 contractNo={} reason={}", c.getContractNo(), e.getMessage(), e);
      }
    }
  }

  /**
   * 按合同各自的出账日生成账单，每天扫描一次。
   *
   * <p>为什么不再用「每月 1 号跑一次生成上月账单」：
   * <ul>
   *   <li>租户的出账日并不统一（1 号 / 15 号 / 25 号…），固定日期覆盖不了；</li>
   *   <li>一个月只跑一次，一旦当天服务没起来或出异常，当月账单就整批缺失，
   *       而且没有任何人会知道——这正是本次要修的问题。</li>
   * </ul>
   *
   * <p>现在改为每日扫描：只处理「billingDay 等于今天」的合同。
   * 出账账期固定为「上一个自然月」（用量按月统计），
   * 而出账动作发生在该月的下一个月的 billingDay。
   *
   * <p>billingDay 为 NULL 的合同沿用旧行为，由 {@link #generateMonthlyBills()} 处理。
   */
  @Scheduled(cron = "0 10 2 * * ?")
  public void generateBillsByBillingDay() {
    runBillingDayGeneration(LocalDate.now(), "定时出账");
  }

  /**
   * 按出账日出账的实际逻辑，定时任务与手动入口共用。
   *
   * @param today  以哪一天为「今天」（单测可传入固定日期）
   * @param source 来源说明，写进站内消息便于区分定时/手动
   */
  public BillGenerationResult runBillingDayGeneration(LocalDate today) {
    return runBillingDayGeneration(today, "手动触发");
  }

  public BillGenerationResult runBillingDayGeneration(LocalDate today, String source) {
    int day = today.getDayOfMonth();
    // 账期就是当月：11-15 出的是 11 月账期的账单（当月费用当月收，
    // 与旧规则方向一致，只是把固定的 1 号换成租户自己的出账日）
    YearMonth target = YearMonth.from(today);

    List<Contract> active = contractRepository.findByStatusIn(ContractStatus.ACTIVE_RAW_VALUES);
    // 只处理「今天正好是它的出账日」的合同，过滤在内存里做，避免为每种天数写一个查询
    List<Contract> due = active.stream()
        .filter(c -> c.getBillingDay() != null && c.getBillingDay() == day)
        .toList();

    if (due.isEmpty()) {
      log.info("今日({})无到期的出账日合同", day);
      return new BillGenerationResult(target.toString(), 0, 0, List.of());
    }

    log.info("按出账日 {} 生成 {} 账期账单，共 {} 份合同", day, target, due.size());
    BillGenerationResult result = generateForContracts(due, target);
    reportGenerationResult(result, source);
    return result;
  }

  /**
   * 计算应缴截止日。
   *
   * <p>合同配置了 billingDay（1-28）时：以「账期所在月的下个月 + billingDay」为出账日，
   * 再加宽限天数。例如账期 2026-11、出账日 15、宽限 5 天 → 2026-12-15 + 5 = 2026-12-20。
   *
   * <p>未配置时沿用旧规则：账期起始日 + 宽限天数（默认 5 天，即 6 号）。
   */
  private LocalDate resolveDueDate(Contract contract, LocalDate periodStart) {
    return computeDueDate(contract == null ? null : contract.getBillingDay(),
        periodStart, billingGraceDays);
  }

  /**
   * 纯函数版本的截止日计算，便于单测覆盖各种日期组合（月末、跨年、闰年）。
   *
   * <p>出账发生在<b>账期当月</b>：11 月账期、出账日 15 → 11-15 出账，宽限 5 天 → 11-20 截止。
   * 这与旧规则（月底出账、月初截止）的方向一致——都是「当月费用当月收」，
   * 只是把固定的 1 号换成租户自己的出账日。
   *
   * @param billingDay 出账日 1-28，null 表示沿用「账期起始日 + 宽限天数」
   * @param periodStart 账期起始日（一般是自然月 1 号）
   * @param graceDays  宽限天数
   */
  static LocalDate computeDueDate(Integer billingDay, LocalDate periodStart, int graceDays) {
    if (billingDay == null || billingDay < 1) {
      return periodStart.plusDays(graceDays);
    }
    int safeDay = Math.min(billingDay, 28);
    YearMonth period = YearMonth.from(periodStart);
    return period.atDay(safeDay).plusDays(graceDays);
  }

  /**
   * 对指定合同批量生成某账期账单，收集成功/失败明细。
   *
   * <p>失败不中断：单个合同异常（如已付款不可覆盖、房间数据缺失）
   * 记入 failures，其余继续生成。
   */
  public BillGenerationResult generateForContracts(List<Contract> contracts, YearMonth month) {
    LocalDate start = month.atDay(1);
    LocalDate end = month.atEndOfMonth();
    String billMonth = month.toString();

    int successCount = 0;
    List<Map<String, Object>> failures = new ArrayList<>();

    for (Contract c : contracts) {
      try {
        createBillForContract(c, start, end, billMonth);
        successCount++;
      } catch (Exception e) {
        Map<String, Object> failure = new LinkedHashMap<>();
        failure.put("contractId", c.getId());
        failure.put("contractNo", c.getContractNo());
        failure.put("roomId", c.getRoomId());
        failure.put("roomNumber", resolveRoomNumber(c.getRoomId()));
        failure.put("reason", e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
        failures.add(failure);
        log.warn("账单生成失败 contractNo={} reason={}", c.getContractNo(), e.getMessage());
      }
    }

    return new BillGenerationResult(billMonth, successCount, contracts.size(), failures);
  }

  /**
   * 把出账结果推送到站内消息，让失败可见。
   *
   * <p>此前失败只写 log.warn——运维不翻日志就永远不知道有 83 间房没出账。
   * 现在无论成功还是失败都留一条系统消息，失败时附带原因清单。
   */
  private void reportGenerationResult(BillGenerationResult result, String source) {
    if (result == null) return;
    try {
      int success = result.successCount();
      int total = result.totalCount();
      int failed = result.failures() == null ? 0 : result.failures().size();

      String title;
      String content;
      if (failed == 0) {
        title = "账单生成完成：" + result.billMonth();
        content = source + "：共 " + total + " 份合同，全部生成成功。";
      } else {
        title = "账单生成有失败：" + result.billMonth() + "（" + failed + " 份）";
        StringBuilder sb = new StringBuilder();
        sb.append(source).append("：共 ").append(total).append(" 份合同，成功 ")
            .append(success).append(" 份，失败 ").append(failed).append(" 份。\n");
        int shown = 0;
        for (Map<String, Object> f : result.failures()) {
          if (shown++ >= 20) {
            sb.append("… 其余 ").append(failed - 20).append(" 条略\n");
            break;
          }
          sb.append("- 合同").append(f.get("contractNo"))
              .append("（房间").append(f.get("roomNumber")).append("）：")
              .append(f.get("reason")).append("\n");
        }
        content = sb.toString().trim();
      }

      SystemMessage msg = new SystemMessage();
      msg.setType(failed == 0 ? "BILL_GENERATION_OK" : "BILL_GENERATION_FAILED");
      msg.setTitle(title);
      msg.setContent(content);
      msg.setIsRead(false);
      systemMessageRepository.save(msg);
    } catch (Exception e) {
      // 消息推送失败不能影响出账本身
      log.warn("出账结果消息推送失败: {}", e.getMessage());
    }
  }


  // 手动触发指定月份的账单生成，month 格式: yyyy-MM
  @Transactional
  public int generateBillsForMonth(String month) {
    if (month == null || month.isBlank()) {
      YearMonth ym = YearMonth.now().minusMonths(1);
      month = ym.toString();
    }
    YearMonth ym = YearMonth.parse(month);
    LocalDate start = ym.atDay(1);
    LocalDate end = ym.atEndOfMonth();
    String billMonth = ym.toString();

    return generateBillsForMonthDetailed(month).successCount();
  }

  /**
   * 批量生成账单，返回结构化的成功/失败明细。
   *
   * <p>此前失败会整体抛异常，前端只能拿到一句拼接文本，无法定位是哪几个房间、
   * 也无法只重试失败项。现在逐个合同收集结果，交给前端展示失败清单并支持重试。
   */
  @Transactional
  public BillGenerationResult generateBillsForMonthDetailed(String month) {
    String targetMonth = month;
    if (targetMonth == null || targetMonth.isBlank()) {
      targetMonth = YearMonth.now().minusMonths(1).toString();
    }
    YearMonth ym = YearMonth.parse(targetMonth);
    LocalDate start = ym.atDay(1);
    LocalDate end = ym.atEndOfMonth();
    String billMonth = ym.toString();

    List<Contract> active = contractRepository.findByStatusIn(ContractStatus.ACTIVE_RAW_VALUES);
    int successCount = 0;
    List<Map<String, Object>> failures = new ArrayList<>();

    for (Contract c : active) {
      try {
        createBillForContract(c, start, end, billMonth);
        successCount++;
      } catch (Exception e) {
        Map<String, Object> failure = new LinkedHashMap<>();
        failure.put("contractId", c.getId());
        failure.put("contractNo", c.getContractNo());
        failure.put("roomId", c.getRoomId());
        failure.put("roomNumber", resolveRoomNumber(c.getRoomId()));
        failure.put("reason", e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
        failures.add(failure);
        log.warn("账单生成失败 contractNo={} reason={}", c.getContractNo(), e.getMessage());
      }
    }

    BillGenerationResult result = new BillGenerationResult(billMonth, successCount, active.size(), failures);
    // 手动出账同样要留痕：失败清单只在响应里返回，关掉页面就看不到了
    reportGenerationResult(result, "手动出账");
    return result;
  }

  private String resolveRoomNumber(Long roomId) {
    if (roomId == null) {
      return null;
    }
    return roomRepository.findById(roomId).map(Room::getRoomNumber).orElse(null);
  }

  // 按合同ID生成账单
  @Transactional
  public int generateBillsForContract(Long contractId) {
    Optional<Contract> contractOpt = contractRepository.findById(contractId);
    if (contractOpt.isEmpty()) {
      throw new IllegalArgumentException("合同不存在");
    }
    Contract c = contractOpt.get();

    if (!ContractStatus.isActive(c.getStatus())) {
      throw new IllegalStateException("只有进行中的合同才能生成账单");
    }

    YearMonth ym = YearMonth.now();
    LocalDate start = ym.atDay(1);
    LocalDate end = ym.atEndOfMonth();
    String billMonth = ym.toString();

    try {
      createBillForContract(c, start, end, billMonth);
      return 1;
    } catch (Exception e) {
      throw new RuntimeException("账单生成失败: " + e.getMessage());
    }
  }

  // 按房间 + 指定月份生成账单（若 month 为空则默认上月）
  @Transactional
  public int generateBillsForRoomAndMonth(Long roomId, String month) {
    if (roomId == null) {
      throw new IllegalArgumentException("房间ID不能为空");
    }

    String targetMonth = month;
    if (targetMonth == null || targetMonth.isBlank()) {
      targetMonth = YearMonth.now().minusMonths(1).toString();
    }

    YearMonth ym = YearMonth.parse(targetMonth);
    LocalDate start = ym.atDay(1);
    LocalDate end = ym.atEndOfMonth();

    List<Contract> contracts = contractRepository.findByRoomId(roomId);
    List<Contract> activeContracts = new ArrayList<>();
    for (Contract c : contracts) {
      if (ContractStatus.isActive(c.getStatus())) {
        activeContracts.add(c);
      }
    }

    if (activeContracts.isEmpty()) {
      throw new IllegalStateException("该房间无进行中的合同，无法生成账单");
    }

    LinkedHashMap<Long, Contract> unique = new LinkedHashMap<>();
    for (Contract c : activeContracts) {
      unique.put(c.getId(), c);
    }

    int count = 0;
    StringBuilder errors = new StringBuilder();
    for (Contract c : unique.values()) {
      try {
        createBillForContract(c, start, end, ym.toString());
        count++;
      } catch (Exception e) {
        errors.append("合同 ").append(c.getContractNo()).append(": ").append(e.getMessage()).append("; ");
      }
    }

    if (errors.length() > 0) {
      throw new RuntimeException("部分账单生成失败: " + errors);
    }
    return count;
  }

  // 按合同 + 指定月份生成/覆盖账单（未付款时会覆盖）
  @Transactional
  public void generateBillForContractAndMonth(Long contractId, String month) {
    if (month == null || month.isBlank()) {
      throw new IllegalArgumentException("月份不能为空");
    }
    Contract c = contractRepository.findById(contractId).orElseThrow(() -> new IllegalArgumentException("合同不存在"));
    if (!ContractStatus.isActive(c.getStatus())) {
      throw new IllegalStateException("只有进行中的合同才能生成账单");
    }
    YearMonth ym = YearMonth.parse(month);
    LocalDate start = ym.atDay(1);
    LocalDate end = ym.atEndOfMonth();
    createBillForContract(c, start, end, ym.toString());
  }

  public void createBillForContract(Contract c, LocalDate start, LocalDate end, String billMonth) {
    double baseRent = c.getMonthlyRent() == null ? 0.0 : c.getMonthlyRent();

    // 获取房间读数：使用 "本期最后一次读数 - 上期最后一次读数" 计算用量
    // 注意：很多场景会在月初(如 1-3 号)补录上月末抄表，因此对本期读数允许一个小的“跨月宽限期”
    double waterUsage = 0.0;
    double electricUsage = 0.0;
    Double prevWaterReading = null;
    Double currWaterReading = null;
    Double prevElectricReading = null;
    Double currElectricReading = null;
    if (c.getRoomId() != null) {
      // 上个月最后一次读数：recordDate < start 的最大值
      MeterReading prev = meterReadingRepository
          .findTopByRoomIdAndRecordDateLessThanOrderByRecordDateDesc(c.getRoomId(), start);
      // 本月（截至 end）最后一次读数：recordDate <= end 的最大值
      MeterReading curr = meterReadingRepository
          .findTopByRoomIdAndRecordDateLessThanEqualOrderByRecordDateDesc(c.getRoomId(), end);

      if (prev != null && curr != null) {
        if (prev.getWaterReading() != null && curr.getWaterReading() != null) {
          waterUsage = Math.max(0.0, curr.getWaterReading() - prev.getWaterReading());
        }
        if (prev.getElectricReading() != null && curr.getElectricReading() != null) {
          electricUsage = Math.max(0.0, curr.getElectricReading() - prev.getElectricReading());
        }
      } else if (curr != null) {
        // 如果没有上月读数，退回到月内首尾读数差（兼容旧数据）
        List<MeterReading> reads = meterReadingRepository
            .findByRoomIdAndRecordDateBetweenOrderByRecordDateAsc(c.getRoomId(), start, end);
        if (reads != null && reads.size() >= 1) {
          MeterReading first = reads.get(0);
          MeterReading last = reads.get(reads.size() - 1);
          if (first.getWaterReading() != null && last.getWaterReading() != null) {
            waterUsage = Math.max(0.0, last.getWaterReading() - first.getWaterReading());
          }
          if (first.getElectricReading() != null && last.getElectricReading() != null) {
            electricUsage = Math.max(0.0, last.getElectricReading() - first.getElectricReading());
          }
        }
      }
    }

    double waterUnit = feeItemRepository.findByName("水费").map(FeeItem::getUnitPrice).orElse(3.5);
    double electricUnit = feeItemRepository.findByName("电费").map(FeeItem::getUnitPrice).orElse(0.6);

    // 楼栋单价将在获取房间信息后优先覆盖（如果配置了）

    double waterAmount = waterUsage * waterUnit;
    double electricAmount = electricUsage * electricUnit;

    double total = baseRent + waterAmount + electricAmount;

    // 如果已存在该合同对应月份的账单，且未付款，则先删除旧账单（及其明细），以便重新生成；若已付款则拒绝覆盖
    billRepository.findByContractIdAndBillMonth(c.getId(), billMonth).ifPresent(existing -> {
      if (BillStatus.isPaid(existing.getStatus())) {
        throw new IllegalStateException("已有已付款账单，不能重新生成");
      }
      List<BillDetail> old = billDetailRepository.findByBillId(existing.getId());
      if (old != null && !old.isEmpty()) {
        billDetailRepository.deleteAll(old);
        billDetailRepository.flush();
      }
      billRepository.deleteById(existing.getId());
      billRepository.flush();
    });

    Bill bill = new Bill();
    bill.setContractId(c.getId());
    bill.setBillMonth(billMonth);
    bill.setTotalAmount(total);
    bill.setStatus("PENDING");
    bill.setGeneratedDate(LocalDateTime.now());
    // 应缴截止日。合同配置了出账日时，从「本账期的出账日」起算宽限期，
    // 这样 15 号出账的租户，截止日自然是 20 号而不是次月 5 号。
    bill.setDueDate(resolveDueDate(c, start));

    // 设置房间和租户信息
    if (c.getRoomId() != null) {
      Room room = roomService.findById(c.getRoomId()).orElse(null);
      if (room != null) {
        bill.setRoomId(room.getId());
        bill.setRoomNumber(room.getRoomNumber());
        if (room.getBuildingId() != null) {
          Building building = buildingRepository.findById(room.getBuildingId()).orElse(null);
          if (building != null) {
            bill.setBuildingName(building.getName());
          }
        }
      }
    }

    // 补充租户信息
    if (c.getTenantId() != null) {
      Tenant tenant = tenantService.findById(c.getTenantId()).orElse(null);
      if (tenant != null) {
        bill.setTenantName(tenant.getName());
        bill.setTenantPhone(tenant.getPhone());
      }
    }

    Bill saved = billRepository.save(bill);
    Long billId = saved.getId();

    // 查询房间信息
    Room room = roomService.findById(c.getRoomId()).orElse(null);

    // 如果房间所在楼栋有自定义单价，则优先使用楼栋单价
    if (room != null && room.getBuildingId() != null) {
      Building b = buildingRepository.findById(room.getBuildingId()).orElse(null);
      if (b != null) {
        if (b.getWaterUnitPrice() != null)
          waterUnit = b.getWaterUnitPrice();
        if (b.getElectricUnitPrice() != null)
          electricUnit = b.getElectricUnitPrice();
      }
    }

    // 保存明细：基础房费、水费、电费
    if (baseRent > 0) {
      BillDetail baseDetail = new BillDetail();
      baseDetail.setBillId(billId);
      baseDetail.setFeeItemId(null);
      baseDetail.setName("基础房费");
      baseDetail.setUsageAmount(1.0);
      baseDetail.setAmount(baseRent);
      billDetailRepository.save(baseDetail);
    }

    if (waterAmount > 0) {
      BillDetail waterDetail = new BillDetail();
      waterDetail.setBillId(billId);
      waterDetail.setFeeItemId(null);
      waterDetail.setName("水费");
      waterDetail.setUsageAmount(waterUsage);
      // 填充上期/本期读数（注意：BillDetail 的 prev/curr 为非持久化字段，仅用于接口返回展示）
      waterDetail.setPrevReading(prevWaterReading);
      waterDetail.setCurrReading(currWaterReading);
      waterDetail.setAmount(waterAmount);
      billDetailRepository.save(waterDetail);
    }

    if (electricAmount > 0) {
      BillDetail elecDetail = new BillDetail();
      elecDetail.setBillId(billId);
      elecDetail.setFeeItemId(null);
      elecDetail.setName("电费");
      elecDetail.setUsageAmount(electricUsage);
      elecDetail.setPrevReading(prevElectricReading);
      elecDetail.setCurrReading(currElectricReading);
      elecDetail.setAmount(electricAmount);
      billDetailRepository.save(elecDetail);
    }
  }
}
