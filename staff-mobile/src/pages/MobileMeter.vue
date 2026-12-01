<template>
  <div class="mobile-form">
    <!-- 顶栏：返回 + 标题 -->
    <header class="form-head">
      <el-button link :icon="ArrowLeft" class="back-link" @click="goBack">返回</el-button>
      <span class="form-head-title">录入水电</span>
      <span class="form-head-spacer"></span>
    </header>

    <!-- 房间信息 -->
    <section class="room-banner">
      <div class="banner-room m-num">{{ roomLabel }}</div>
      <div class="banner-hint">日期：{{ form.recordDate }}</div>
    </section>

    <!-- 拍照识别：现场拍表盘，自动填入下方读数 -->
    <div class="ocr-entry">
      <input
        ref="fileInput"
        type="file"
        accept="image/*"
        capture="environment"
        style="display: none"
        @change="onPickImage"
      />
      <el-button
        class="ocr-btn"
        :loading="recognizing"
        @click="fileInput?.click()"
      >
        <el-icon v-if="!recognizing"><Camera /></el-icon>
        {{ recognizing ? '识别中…' : '拍照识别读数' }}
      </el-button>
      <p v-if="ocrHint" class="ocr-hint">{{ ocrHint }}</p>
    </div>

    <!-- 读数表单 -->
    <div class="m-card">
      <div class="field">
        <label class="field-label">水表读数</label>
        <el-input-number
          v-model="form.waterReading"
          :min="0"
          :step="1"
          controls-position="right"
          class="field-input"
        />
        <p v-if="waterUsage !== null" class="field-hint">
          本次用量 <span class="m-num" :class="{ 'is-negative': waterUsage < 0 }">{{ waterUsage }}</span>
          （上次 {{ lastWater ?? '无记录' }}）
          <span v-if="waterSamples >= 2" class="field-avg">
            · 历史均值 {{ formatNum(waterAvg) }}
          </span>
        </p>
        <!-- 即时异常提示，不必等到提交才告诉用户 -->
        <p v-if="anomalyWater" class="field-warn">{{ anomalyWater }}</p>
      </div>

      <div class="field">
        <label class="field-label">电表读数</label>
        <el-input-number
          v-model="form.electricReading"
          :min="0"
          :step="1"
          controls-position="right"
          class="field-input"
        />
        <p v-if="electricUsage !== null" class="field-hint">
          本次用量 <span class="m-num" :class="{ 'is-negative': electricUsage < 0 }">{{ electricUsage }}</span>
          （上次 {{ lastElectric ?? '无记录' }}）
          <span v-if="electricSamples >= 2" class="field-avg">
            · 历史均值 {{ formatNum(electricAvg) }}
          </span>
        </p>
        <p v-if="anomalyElectric" class="field-warn">{{ anomalyElectric }}</p>
      </div>

      <div class="field">
        <label class="field-label">抄表日期</label>
        <el-date-picker
          v-model="form.recordDate"
          type="date"
          value-format="YYYY-MM-DD"
          class="field-input"
        />
      </div>
    </div>

    <div class="footer-action">
      <el-button type="primary" :loading="saving" class="submit-btn" @click="submit">提交</el-button>
    </div>
  </div>
</template>

<script setup>
import { computed, onMounted, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import { ArrowLeft, Camera } from '@element-plus/icons-vue'
import { getMobileRoomSummary, saveMeterReadings, getLastMeterReadings, getMeterReadings, recognizeMeterImage, getErrorMessage } from '@/api'
import { enqueueOfflineMeterReading } from '@/utils/mobileOffline'

const route = useRoute()
const router = useRouter()
const saving = ref(false)
const roomId = computed(() => Number(route.params.roomId))
const roomLabel = ref('')
const lastWater = ref(null)
const lastElectric = ref(null)

/* 历史用量基线：取最近几条记录算平均，用于提交前的异常检测 */
const waterAvg = ref(0)
const electricAvg = ref(0)
const waterSamples = ref(0)
const electricSamples = ref(0)

/** 本次用量 = 当前输入 − 上次读数；任一缺失则为 null。 */
const waterUsage = computed(() => usageOf(form.value.waterReading, lastWater.value))
const electricUsage = computed(() => usageOf(form.value.electricReading, lastElectric.value))

function formatNum(v) {
  const n = Number(v)
  return Number.isFinite(n) ? String(Number(n.toFixed(2))) : '-'
}

/** 单表异常判断，返回提示文案（空串表示正常）。 */
function anomalyOf(label, usage, avg, samples) {
  if (usage == null || samples < 2) return ''
  if (usage < 0) return `${label}读数小于上次，请确认是否抄反`
  if (avg <= 0) return usage > 0 ? `${label}历史用量为 0，本次 ${formatNum(usage)}` : ''
  const ratio = usage / avg
  if (ratio >= 3) return `${label}是历史均值的 ${ratio.toFixed(1)} 倍，请确认读数`
  if (usage === 0) return `${label}用量为 0，历史均值 ${formatNum(avg)}`
  return ''
}

const anomalyWater = computed(() => anomalyOf('水表', waterUsage.value, waterAvg.value, waterSamples.value))
const anomalyElectric = computed(() => anomalyOf('电表', electricUsage.value, electricAvg.value, electricSamples.value))

function usageOf(current, last) {
  if (last == null || current == null) return null
  const diff = Number(current) - Number(last)
  return Number.isFinite(diff) ? Math.round(diff * 100) / 100 : null
}

const form = ref({
  recordDate: new Date().toISOString().slice(0, 10),
  waterReading: 0,
  electricReading: 0
})

function goBack() {
  if (window.history.length > 1) {
    router.back()
    return
  }

  const from = String(route.query.from || '')
  if (from === 'meter-tasks') {
    router.push('/mobile/meter-tasks')
    return
  }
  if (from === 'room') {
    router.push(`/mobile/room/${roomId.value}`)
    return
  }
  router.push('/mobile/home')
}

// —— 拍照识别 ——
const fileInput = ref(null)
const recognizing = ref(false)
const ocrHint = ref('')

/**
 * 现场拍表盘 → 识别 → 只回填「本房间」的读数。
 *
 * <p>单房间模式只认与当前房间匹配的那一行；匹配不到就提示，
 * 绝不把别的房间读数填进来。填入后仍需用户核对再提交。
 */
async function onPickImage(event) {
  const file = event.target.files?.[0]
  event.target.value = ''
  if (!file) return

  ocrHint.value = ''
  recognizing.value = true
  try {
    const { data } = await recognizeMeterImage(file, roomId.value)
    const rows = data?.rows || []
    if (rows.length === 0) {
      ocrHint.value = '未识别出读数，请重拍或手工录入'
      return
    }

    // 优先取与当前房间匹配的行
    const own = rows.find(r => r.roomId === roomId.value)
    const target = own || (rows.length === 1 ? rows[0] : null)

    if (!target) {
      ocrHint.value = `识别到 ${rows.length} 行，但都无法确定属于本房间，请手工录入`
      return
    }
    if (target.roomId != null && target.roomId !== roomId.value) {
      ocrHint.value = `识别到的房间（${target.roomLabel || target.roomNumber}）与当前房间不一致，已忽略`
      return
    }

    let filled = []
    const missing = []
    if (target.waterReading != null) {
      form.value.waterReading = target.waterReading
      filled.push('水表')
    } else {
      missing.push('水表')
    }
    if (target.electricReading != null) {
      form.value.electricReading = target.electricReading
      filled.push('电表')
    } else {
      missing.push('电表')
    }
    if (target.recordDate) {
      form.value.recordDate = target.recordDate
    }

    if (filled.length === 0) {
      ocrHint.value = `识别到房间但${missing.join('、')}读数为空，请手填或重拍`
      return
    }

    const lowConfidence = target.confidence != null && target.confidence < 0.85
    if (lowConfidence) {
      ocrHint.value = `已填入${filled.join('/')}读数，但识别置信度较低，请仔细核对`
    } else if (missing.length > 0) {
      // 部分识别成功：明确告诉用户还差什么，避免误以为都填好了
      ocrHint.value = `已填入${filled.join('/')}读数，${missing.join('、')}未识别到，请手工填写`
    } else {
      ocrHint.value = `已填入${filled.join('/')}读数，请核对后提交`
    }
    if (data.sample) {
      ocrHint.value += '（当前为示例数据，未配置视觉模型）'
    }
  } catch (error) {
    ocrHint.value = getErrorMessage(error, '识别失败，请手工录入')
  } finally {
    recognizing.value = false
  }
}

async function submit() {
  // 异常检测：与历史平均用量偏差过大时先让用户确认，避免抄错位直接生成离谱账单
  const warning = detectAnomaly()
  if (warning) {
    try {
      await ElMessageBox.confirm(warning, '读数异常，请确认', {
        type: 'warning',
        confirmButtonText: '确认无误',
        cancelButtonText: '返回修改'
      })
    } catch {
      return // 用户选择返回修改
    }
  }

  saving.value = true
  try {
    await saveMeterReadings([{ roomId: roomId.value, ...form.value }])
    ElMessage.success('录入成功')
    goBack()
  } catch (_) {
    enqueueOfflineMeterReading({ roomId: roomId.value, ...form.value })
    ElMessage.warning('网络异常，已离线暂存，恢复网络后将自动上传')
    goBack()
  } finally {
    saving.value = false
  }
}

/**
 * 与历史平均用量比对，返回提示文案；无异常返回空串。
 *
 * 现场最常见的错误是抄错表位（比如把上月的数抄成本月的），
 * 结果是 0 用量或翻几倍。这里在提交前拦一道，让用户确认。
 * 历史样本不足 2 条时不判断——基线不可靠，误报比漏报更烦人。
 */
function detectAnomaly() {
  // 复用界面上同一套判断，避免提示口径不一致
  return [anomalyWater.value, anomalyElectric.value].filter(Boolean).join('；')
}

onMounted(async () => {
  // 房间信息、上次读数、历史基线并行取，减少等待
  const summaryPromise = getMobileRoomSummary(roomId.value).catch(() => null)
  const lastPromise = getLastMeterReadings({ beforeDate: form.value.recordDate }).catch(() => null)
  const baselinePromise = loadUsageBaseline()

  const [res, lastRes] = await Promise.all([summaryPromise, lastPromise, baselinePromise])

  if (res) {
    if (res.data?.canOperate === false) {
      ElMessage.warning('当前账号仅可查看，无法录入水电')
      goBack()
      return
    }
    const room = res.data?.room
    if (room) {
      roomLabel.value = `${room.buildingName} ${room.roomNumber}`
    }
  }
  if (!roomLabel.value) {
    roomLabel.value = `房间 ${roomId.value}`
  }

  // 上次读数用于算本次用量
  const last = lastRes?.data?.[String(roomId.value)]
  if (last) {
    lastWater.value = last.waterReading ?? null
    lastElectric.value = last.electricReading ?? null
  }
})

/**
 * 取本房间最近若干条读数，算出历史平均用量，作为异常检测的基线。
 *
 * 用相邻两条读数之差得到每期用量；只取最近 6 期，样本太少
 * （< 2 期）时不做判断，避免新房第一次抄表就误报。
 */
async function loadUsageBaseline() {
  try {
    const res = await getMeterReadings({ roomId: roomId.value })
    const rows = Array.isArray(res.data) ? res.data : (res.data?.content || [])
    if (rows.length < 3) return // 至少 3 条读数才能算出 2 期用量

    // 按日期升序，逐对求差
    const sorted = [...rows]
      .filter(r => r.recordDate)
      .sort((a, b) => String(a.recordDate).localeCompare(String(b.recordDate)))
      .slice(-6)

    const waterDiffs = []
    const electricDiffs = []
    for (let i = 1; i < sorted.length; i++) {
      const prev = sorted[i - 1]
      const curr = sorted[i]
      if (prev.waterReading != null && curr.waterReading != null) {
        const d = Number(curr.waterReading) - Number(prev.waterReading)
        if (Number.isFinite(d) && d >= 0) waterDiffs.push(d)
      }
      if (prev.electricReading != null && curr.electricReading != null) {
        const d = Number(curr.electricReading) - Number(prev.electricReading)
        if (Number.isFinite(d) && d >= 0) electricDiffs.push(d)
      }
    }

    if (waterDiffs.length >= 2) {
      waterAvg.value = waterDiffs.reduce((s, v) => s + v, 0) / waterDiffs.length
      waterSamples.value = waterDiffs.length
    }
    if (electricDiffs.length >= 2) {
      electricAvg.value = electricDiffs.reduce((s, v) => s + v, 0) / electricDiffs.length
      electricSamples.value = electricDiffs.length
    }
  } catch {
    // 基线取不到就不做异常检测，不打扰正常录入
  }
}
</script>

<style scoped>
.mobile-form {
  padding: var(--m-gutter);
  padding-bottom: calc(var(--m-gutter) + 72px + var(--m-safe-bottom));
  display: flex;
  flex-direction: column;
  gap: var(--m-gap);
  min-height: 100%;
  box-sizing: border-box;
}

/* 顶栏 */
.form-head {
  display: flex;
  align-items: center;
  gap: 8px;
  min-height: 40px;
}

.back-link {
  flex: 0 0 auto;
  color: var(--accent-3);
}

.form-head-title {
  font-size: 17px;
  font-weight: 700;
  color: var(--text-main);
}

.form-head-spacer {
  flex: 1;
}

/* 房间横幅 */
.room-banner {
  padding: 16px var(--m-gutter);
  background: linear-gradient(135deg, var(--accent-3), var(--accent-4));
  border-radius: var(--m-radius);
  color: var(--text-inverse);
}

.banner-room {
  font-size: 18px;
  font-weight: 700;
  line-height: 1.3;
}

.banner-hint {
  font-size: 12px;
  opacity: 0.85;
  margin-top: 4px;
}

/* 表单字段 */
.field {
  padding: 12px 0;
  border-bottom: 1px solid var(--border-color);
}

.field:last-child {
  border-bottom: none;
  padding-bottom: 0;
}

.field:first-child {
  padding-top: 0;
}

.field-label {
  display: block;
  font-size: 13px;
  color: var(--text-muted);
  margin-bottom: 8px;
}

.field-input {
  width: 100%;
}

.field-input :deep(.el-input__wrapper) {
  min-height: var(--m-tap);
  border-radius: 10px;
}

.field-hint {
  margin: 8px 0 0;
  font-size: 12px;
  color: var(--text-muted);
  line-height: 1.5;
}

.field-hint .m-num {
  font-weight: 700;
  color: var(--accent-3);
  font-size: 14px;
}

.field-hint .m-num.is-negative {
  color: var(--danger-color);
}

/* 历史均值：弱化，只作参考 */
.field-avg {
  color: var(--text-muted);
}

/* 异常即时提示：黄底，不阻断录入 */
.field-warn {
  margin: 6px 0 0;
  padding: 6px 10px;
  border-radius: 8px;
  font-size: 12px;
  line-height: 1.5;
  color: var(--warning-color);
  background: color-mix(in srgb, var(--warning-color) 10%, transparent);
  border: 1px solid color-mix(in srgb, var(--warning-color) 28%, transparent);
}

/* 底部提交 */
.footer-action {
  position: fixed;
  left: 0;
  right: 0;
  bottom: calc(56px + var(--m-safe-bottom));
  padding: 10px var(--m-gutter);
  background: var(--bg-surface);
  border-top: 1px solid var(--border-color);
  max-width: 520px;
  margin: 0 auto;
  z-index: 10;
}

.submit-btn {
  width: 100%;
  min-height: var(--m-tap);
  border-radius: 10px;
}

/* 拍照识别入口 */
.ocr-entry {
  margin: 10px 12px 0;
}

.ocr-btn {
  width: 100%;
  min-height: var(--m-tap);
  border-radius: 10px;
}

.ocr-hint {
  margin: 8px 2px 0;
  font-size: 12px;
  line-height: 1.5;
  color: var(--text-muted, #6c7a96);
}
</style>
