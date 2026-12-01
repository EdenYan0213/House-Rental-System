<template>
  <PullRefresh :on-refresh="refresh">
    <div class="mobile-page" v-loading="loading">
      <!-- 页头 -->
      <header class="m-head">
        <h1 class="m-head-title">抄表任务</h1>
        <p class="m-head-sub">
          待抄 <span class="m-num count">{{ filteredRows.length }}</span> 间
          <span v-if="pendingUploadCount > 0" class="pending-hint">
            · {{ pendingUploadCount }} 条待上传
          </span>
        </p>
      </header>

      <!-- 两个录入入口：拍照识别（一次多行）/ 批量增量（整栋同增量） -->
      <div class="ocr-entry">
        <input
          ref="ocrInput"
          type="file"
          accept="image/*"
          capture="environment"
          style="display: none"
          @change="onPickPage"
        />
        <div class="entry-row">
          <el-button class="ocr-btn" :loading="ocrBusy" @click="ocrInput?.click()">
            <el-icon v-if="!ocrBusy"><Camera /></el-icon>
            {{ ocrBusy ? '识别中…' : '拍整页抄表本' }}
          </el-button>
          <el-button class="ocr-btn" @click="enterBatchMode">
            <el-icon><Operation /></el-icon>
            批量录入
          </el-button>
        </div>
        <p v-if="ocrHint" class="ocr-tip">{{ ocrHint }}</p>
      </div>

      <!-- 批量模式工具条：勾选房间后统一给增量 -->
      <div v-if="batchMode" class="batch-bar">
        <div class="batch-bar-head">
          <span class="batch-count">
            已选 <strong class="m-num">{{ selectedRoomIds.length }}</strong> 间
          </span>
          <div class="batch-bar-ops">
            <button type="button" class="batch-link" @click="selectAllVisible">全选</button>
            <button type="button" class="batch-link" @click="clearSelection">清空</button>
            <button type="button" class="batch-link" @click="batchMode = false">退出</button>
          </div>
        </div>
      </div>

      <!-- 筛选：搜索 + 楼栋 -->
      <div class="filter-row">
        <el-input
          v-model="query"
          clearable
          placeholder="搜索房间号 / 租户"
          :prefix-icon="Search"
          class="filter-search"
          @keyup.enter="applyFilter"
          @clear="applyFilter"
        />
        <el-select
          v-model="buildingId"
          clearable
          placeholder="楼栋"
          class="filter-select"
          @change="applyFilter"
        >
          <el-option v-for="item in buildings" :key="item.id" :label="item.name" :value="item.id" />
        </el-select>
      </div>

      <!-- 任务卡列表 -->
      <div v-if="filteredRows.length > 0" class="task-list">
        <article
          v-for="row in filteredRows"
          :key="row.roomId"
          class="m-card task-card"
          :class="{ 'is-selected': batchMode && selectedRoomIds.includes(row.roomId) }"
          @click="onCardClick(row)"
        >
          <!-- 批量模式下左侧出现勾选框 -->
          <div v-if="batchMode" class="task-check">
            <el-icon v-if="selectedRoomIds.includes(row.roomId)" :size="18" class="check-on"><CircleCheckFilled /></el-icon>
            <el-icon v-else :size="18" class="check-off"><CircleCheck /></el-icon>
          </div>

          <div class="task-body">
            <div class="task-top">
              <div class="task-room">
                <span class="room-no m-num">{{ row.roomNumber || '-' }}</span>
                <span class="room-building">{{ row.buildingName || '' }}</span>
              </div>
              <el-tag v-if="row.pendingUpload" type="warning" size="small" effect="light">
                待上传
              </el-tag>
            </div>

            <div class="task-meta">
              <span class="meta-tenant">{{ row.tenantName || '空置房间' }}</span>
              <span class="meta-sep">·</span>
              <span>上次 {{ row.lastRecordDate || '从未抄表' }}</span>
            </div>

            <div class="task-readings">
              <div class="reading">
                <span class="reading-label">水</span>
                <span class="reading-value m-num">{{ formatNum(row.lastWater) }}</span>
              </div>
              <div class="reading">
                <span class="reading-label">电</span>
                <span class="reading-value m-num">{{ formatNum(row.lastElectric) }}</span>
              </div>
              <el-button
                v-if="!batchMode"
                type="primary"
                size="small"
                class="reading-action"
                @click.stop="goInput(row.roomId)"
              >
                录入
              </el-button>
            </div>
          </div>
        </article>
      </div>

      <!-- 空态 -->
      <div v-else-if="!loading" class="m-card empty-state">
        <el-icon :size="32" class="empty-icon"><CircleCheck /></el-icon>
        <p class="empty-title">今日抄表已完成</p>
        <p class="empty-desc">没有待抄的房间，下拉可刷新。</p>
      </div>
      <!-- 识别结果确认弹层 -->
      <el-drawer
        v-model="ocrDrawer"
        title="确认识别结果"
        direction="btt"
        size="80%"
        :close-on-click-modal="false"
      >
        <p class="ocr-summary">
          共 {{ ocrRows.length }} 行，已匹配
          <strong class="ok">{{ ocrMatchedCount }}</strong>，需处理
          <strong class="warn">{{ ocrRows.length - ocrMatchedCount }}</strong>
        </p>
        <p v-if="ocrSample" class="ocr-tip">当前为示例数据（未配置视觉模型）</p>
        <p v-if="ocrNeedsInputCount > 0" class="ocr-low" style="margin-bottom: 10px">
          有 {{ ocrNeedsInputCount }} 行信息不完整（房间或读数缺失），请补全后再导入
        </p>

        <div v-for="(row, idx) in ocrRows" :key="idx" class="ocr-row">
          <div class="ocr-row-head">
            <span class="ocr-room">
              {{ row.roomId ? (row.buildingName ? row.buildingName + ' / ' : '') + row.roomLabel : '未匹配' }}
            </span>
            <el-tag
              size="small"
              :type="row.roomId ? 'success' : 'danger'"
            >{{ row.roomId ? '可导入' : '需选择房间' }}</el-tag>
          </div>

          <el-select
            v-if="!row.roomId"
            v-model="row.roomId"
            filterable
            placeholder="选择房间"
            size="small"
            style="width: 100%; margin-bottom: 8px"
          >
            <el-option v-for="r in roomOptions" :key="r.id" :label="r.label" :value="r.id" />
          </el-select>

          <div class="ocr-fields">
            <div class="ocr-field">
              <label>水表</label>
              <el-input-number v-model="row.waterReading" :min="0" :step="0.1" size="small" controls-position="right" />
            </div>
            <div class="ocr-field">
              <label>电表</label>
              <el-input-number v-model="row.electricReading" :min="0" :step="0.1" size="small" controls-position="right" />
            </div>
          </div>

          <p v-if="row.confidence != null && row.confidence < 0.85" class="ocr-low">
            识别置信度较低（{{ Math.round(row.confidence * 100) }}%），请核对
          </p>
        </div>

        <template #footer>
          <el-button @click="ocrDrawer = false">取消</el-button>
          <el-button type="primary" :loading="ocrSaving" :disabled="ocrValidRows.length === 0" @click="saveOcrRows">
            导入 {{ ocrValidRows.length }} 条
          </el-button>
        </template>
      </el-drawer>

      <!-- 批量录入：给已勾选房间统一加增量，按上期读数自动累加 -->
      <el-drawer
        v-model="batchVisible"
        title="批量录入读数"
        direction="btt"
        size="70%"
        :close-on-click-modal="false"
      >
        <p class="batch-tip">
          按「上期读数 + 增量」生成。共勾选
          <strong class="ok">{{ selectedRoomIds.length }}</strong> 间，
          没有历史读数的房间会被跳过。
        </p>

        <el-form label-position="top" class="create-form">
          <el-form-item label="抄表日期">
            <el-date-picker
              v-model="batchForm.recordDate"
              type="date"
              value-format="YYYY-MM-DD"
              placeholder="选择日期"
              class="full-width"
              :disabled-date="d => d.getTime() > Date.now()"
            />
          </el-form-item>

          <el-row :gutter="10">
            <el-col :span="12">
              <el-form-item label="水表增量（吨）">
                <el-input-number
                  v-model="batchForm.waterDelta"
                  :min="0"
                  :step="1"
                  :precision="2"
                  class="full-width"
                  placeholder="不改"
                />
              </el-form-item>
            </el-col>
            <el-col :span="12">
              <el-form-item label="电表增量（度）">
                <el-input-number
                  v-model="batchForm.electricDelta"
                  :min="0"
                  :step="10"
                  :precision="2"
                  class="full-width"
                  placeholder="不改"
                />
              </el-form-item>
            </el-col>
          </el-row>
          <p class="batch-hint">留空表示该表沿用上期读数，不产生用量。</p>

          <el-form-item>
            <el-checkbox v-model="batchForm.overwrite">
              覆盖该日期已存在的抄表记录
            </el-checkbox>
          </el-form-item>
        </el-form>

        <template #footer>
          <el-button @click="batchVisible = false">取消</el-button>
          <el-button
            type="primary"
            :loading="batchSubmitting"
            :disabled="selectedRoomIds.length === 0"
            @click="submitBatch"
          >
            录入 {{ selectedRoomIds.length }} 间
          </el-button>
        </template>
      </el-drawer>
    </div>

    <!-- 批量模式底部操作条 -->
    <div v-if="batchMode && selectedRoomIds.length > 0" class="batch-footer">
      <span class="batch-footer-count">已选 {{ selectedRoomIds.length }} 间</span>
      <el-button type="primary" @click="openBatchConfirm">批量录入</el-button>
    </div>
  </PullRefresh>
</template>

<script setup>
import PullRefresh from '../components/PullRefresh.vue'
import { computed, onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { Search, CircleCheck, CircleCheckFilled, Camera, Operation } from '@element-plus/icons-vue'
import { getBuildings, getContracts, getMeterReadings, getRoomOptions, recognizeMeterImage, saveMeterReadings, generateMeterReadingsByDelta, getErrorMessage } from '@/api'
import { getOfflineMeterQueue, syncOfflineMeterReadings } from '@/utils/mobileOffline'
import { unwrapList } from '@/utils/mobileApi'

const router = useRouter()
const loading = ref(false)
const query = ref('')
const buildingId = ref(null)
const buildings = ref([])
const rows = ref([])

const pendingUploadCount = computed(() =>
  rows.value.filter(item => item.pendingUpload).length
)

const filteredRows = computed(() => {
  const q = query.value.trim().toLowerCase()
  return rows.value.filter(item => {
    if (buildingId.value && Number(item.buildingId) !== Number(buildingId.value)) return false
    if (!q) return true
    return [item.roomNumber, item.tenantName, item.contractNo].some(text => String(text || '').toLowerCase().includes(q))
  })
})

function formatNum(value) {
  if (value === null || value === undefined) return '-'
  return Number(value).toFixed(2)
}

/* ---------- 批量录入 ----------
 * 现场抄表时整栋楼的用量往往接近，逐间点进去录入效率太低。
 * 这里允许勾选多间后统一给「水/电增量」，由后端按上期读数累加生成。
 */
const batchMode = ref(false)
const batchVisible = ref(false)
const batchSubmitting = ref(false)
const selectedRoomIds = ref([])
const batchForm = ref({
  recordDate: new Date().toISOString().slice(0, 10),
  waterDelta: null,
  electricDelta: null,
  overwrite: false
})

function enterBatchMode() {
  batchMode.value = true
  selectedRoomIds.value = []
}

function exitBatchMode() {
  batchMode.value = false
  selectedRoomIds.value = []
}

function toggleSelect(roomId) {
  const idx = selectedRoomIds.value.indexOf(roomId)
  if (idx >= 0) selectedRoomIds.value.splice(idx, 1)
  else selectedRoomIds.value.push(roomId)
}

function selectAllVisible() {
  selectedRoomIds.value = filteredRows.value.map(r => r.roomId)
}

function clearSelection() {
  selectedRoomIds.value = []
}

/** 批量模式下点卡片即勾选；否则进单间录入。 */
function onCardClick(row) {
  if (batchMode.value) toggleSelect(row.roomId)
  else goInput(row.roomId)
}

function openBatchConfirm() {
  if (selectedRoomIds.value.length === 0) {
    ElMessage.warning('请先勾选房间')
    return
  }
  batchForm.value.recordDate = new Date().toISOString().slice(0, 10)
  batchForm.value.waterDelta = null
  batchForm.value.electricDelta = null
  batchForm.value.overwrite = false
  batchVisible.value = true
}

async function submitBatch() {
  const water = batchForm.value.waterDelta
  const electric = batchForm.value.electricDelta
  // 两个增量都为空等于什么都没改，直接挡掉，避免生成一堆「零用量」记录
  if ((water === null || water === undefined || water === '') &&
      (electric === null || electric === undefined || electric === '')) {
    ElMessage.warning('请至少填写一个增量')
    return
  }
  batchSubmitting.value = true
  try {
    const res = await generateMeterReadingsByDelta({
      roomIds: selectedRoomIds.value,
      recordDate: batchForm.value.recordDate,
      waterDelta: water === '' ? null : water,
      electricDelta: electric === '' ? null : electric,
      overwrite: batchForm.value.overwrite
    })
    const data = res.data || {}
    const created = data.created ?? 0
    const updated = data.updated ?? 0
    const skipped = data.skipped?.length ?? data.skipped ?? 0

    let msg = `新增 ${created} 条`
    if (updated) msg += `，更新 ${updated} 条`
    if (skipped) msg += `，跳过 ${skipped} 间（无历史读数）`
    ElMessage.success(msg)

    batchVisible.value = false
    exitBatchMode()
    await refresh()
  } catch (e) {
    ElMessage.error(getErrorMessage(e, '批量录入失败'))
  } finally {
    batchSubmitting.value = false
  }
}

function goInput(roomId) {
  router.push({
    path: `/mobile/meter/${roomId}`,
    query: { from: 'meter-tasks' }
  })
}

function applyFilter() {
  // computed filter only
}

function refresh() {
  load()
}

async function load() {
  loading.value = true
  try {
    const syncResult = await syncOfflineMeterReadings()
    if (syncResult.uploaded > 0) {
      ElMessage.success(`已自动补传${syncResult.uploaded}条离线抄表记录`)
    }

    const [buildingRes, contractRes] = await Promise.all([
      getBuildings(),
      getContracts({ status: 'ACTIVE', page: 0, size: 500 })
    ])

    buildings.value = unwrapList(buildingRes.data)
    const contracts = unwrapList(contractRes.data)
    const today = new Date().toISOString().slice(0, 10)
    const lastDate = new Date(Date.now() - 24 * 3600 * 1000).toISOString().slice(0, 10)

    const meterCache = new Map()
    const pendingQueue = getOfflineMeterQueue()
    const pendingKeySet = new Set(pendingQueue.map(item => `${item.roomId}_${item.recordDate}`))
    const mapped = []
    for (const contract of contracts) {
      if (!contract.roomId) continue

      let roomReadings = meterCache.get(contract.roomId)
      if (!roomReadings) {
        const res = await getMeterReadings({ roomId: contract.roomId })
        roomReadings = unwrapList(res.data)
        meterCache.set(contract.roomId, roomReadings)
      }

      const todayExists = roomReadings.some(item => item.recordDate === today)
      if (todayExists) continue

      const lastRecord = roomReadings.find(item => item.recordDate <= lastDate) || roomReadings[0]
      mapped.push({
        roomId: contract.roomId,
        roomNumber: contract.roomNumber,
        tenantName: contract.tenantName,
        contractNo: contract.contractNo,
        buildingName: contract.buildingName,
        buildingId: buildings.value.find(b => b.name === contract.buildingName)?.id,
        lastRecordDate: lastRecord?.recordDate,
        lastWater: lastRecord?.waterReading,
        lastElectric: lastRecord?.electricReading,
        pendingUpload: pendingKeySet.has(`${contract.roomId}_${today}`)
      })
    }

    rows.value = mapped
  } catch (_) {
    ElMessage.error('加载抄表任务失败')
  } finally {
    loading.value = false
  }
}


// —— 整页拍照识别 ——
const ocrInput = ref(null)
const ocrBusy = ref(false)
const ocrSaving = ref(false)
const ocrDrawer = ref(false)
const ocrRows = ref([])
const ocrHint = ref('')
const ocrSample = ref(false)
const roomOptions = ref([])

const ocrMatchedCount = computed(() => ocrRows.value.filter(r => r.roomId != null).length)
const ocrValidRows = computed(() => ocrRows.value.filter(rowComplete))

/** 一行是否可导入：房间 + 两个读数齐全（日期缺失时用今天兜底，已在识别时补） */
function rowComplete(r) {
  return r.roomId != null && r.waterReading != null && r.electricReading != null
}

/** 仍需补信息的行数 */
const ocrNeedsInputCount = computed(() => ocrRows.value.filter(r => !rowComplete(r)).length)

async function loadRoomOptions() {
  if (roomOptions.value.length > 0) return
  try {
    // 带楼栋名，避免 4 个「101」无法区分
    const { data } = await getRoomOptions()
    roomOptions.value = (Array.isArray(data) ? data : []).map(r => ({
      id: r.id,
      label: r.label || String(r.id),
      roomNumber: r.roomNumber,
      buildingName: r.buildingName
    }))
  } catch {
    roomOptions.value = []
  }
}

async function onPickPage(event) {
  const file = event.target.files?.[0]
  event.target.value = ''
  if (!file) return

  ocrHint.value = ''
  ocrBusy.value = true
  try {
    await loadRoomOptions()
    const { data } = await recognizeMeterImage(file)
    const rows = (data?.rows || []).map(r => ({
      ...r,
      recordDate: r.recordDate || new Date().toISOString().slice(0, 10)
    }))
    if (rows.length === 0) {
      ocrHint.value = '未识别出任何记录，请重拍或改用逐个录入'
      return
    }
    ocrRows.value = rows
    ocrSample.value = Boolean(data.sample)
    ocrDrawer.value = true
  } catch (error) {
    ocrHint.value = getErrorMessage(error, '识别失败，请重试')
  } finally {
    ocrBusy.value = false
  }
}

async function saveOcrRows() {
  const rows = ocrValidRows.value
  if (rows.length === 0) return
  ocrSaving.value = true
  try {
    await saveMeterReadings(rows.map(r => ({
      roomId: r.roomId,
      recordDate: r.recordDate,
      waterReading: r.waterReading,
      electricReading: r.electricReading
    })))
    ElMessage.success(`已导入 ${rows.length} 条`)
    ocrDrawer.value = false
    ocrRows.value = []
    ocrHint.value = ''
    await refresh?.()
  } catch (error) {
    ElMessage.error(getErrorMessage(error, '导入失败'))
  } finally {
    ocrSaving.value = false
  }
}


onMounted(load)
</script>

<style scoped>
/* 筛选行：搜索占主要宽度，楼栋下拉定宽 */
.filter-row {
  display: flex;
  gap: 10px;
}

.filter-search {
  flex: 1;
  min-width: 0;
}

.filter-select {
  width: 108px;
  flex: 0 0 auto;
}

.filter-row :deep(.el-input__wrapper) {
  min-height: var(--m-tap);
  border-radius: 10px;
}

.filter-row :deep(.el-select__wrapper) {
  min-height: var(--m-tap);
  border-radius: 10px;
}

.count {
  color: var(--accent-3);
  font-weight: 700;
  font-size: 15px;
}

.pending-hint {
  color: var(--warning-color, #b3761a);
  font-size: 12px;
}

/* ---------- 任务卡 ---------- */
.task-list {
  /* 批量模式下底部有固定操作条，给列表留出空间避免遮住末尾卡片 */
  padding-bottom: 8px;
  display: flex;
  flex-direction: column;
  gap: var(--m-gap);
}

.task-card {
  display: flex;
  flex-direction: row;
  align-items: flex-start;
  gap: 10px;
}

.task-top {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}

.task-room {
  display: flex;
  align-items: baseline;
  gap: 8px;
  min-width: 0;
}

.room-no {
  font-size: 20px;
  font-weight: 700;
  color: var(--text-main);
  letter-spacing: -0.02em;
  line-height: 1.2;
}

.room-building {
  font-size: 12px;
  color: var(--text-muted);
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.task-meta {
  display: flex;
  align-items: center;
  gap: 5px;
  font-size: 12px;
  color: var(--text-muted);
  flex-wrap: wrap;
}

.meta-tenant {
  color: var(--text-main);
  font-weight: 500;
}

.meta-sep {
  opacity: 0.4;
}

/* 读数 + 录入按钮同一行 */
.task-readings {
  display: flex;
  align-items: center;
  gap: 16px;
  padding-top: 10px;
  border-top: 1px solid var(--border-color);
}

.reading {
  display: flex;
  align-items: baseline;
  gap: 5px;
}

.reading-label {
  font-size: 11px;
  color: var(--text-muted);
}

.reading-value {
  font-size: 15px;
  font-weight: 600;
  color: var(--text-main);
}

.reading-action {
  margin-left: auto;
  min-height: 34px;
  border-radius: 8px;
}

/* ---------- 空态 ---------- */
.empty-state {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 8px;
  padding: 40px 20px;
  text-align: center;
}

.empty-icon {
  color: var(--accent-3);
  opacity: 0.5;
}

.empty-title {
  margin: 0;
  font-size: 15px;
  font-weight: 600;
  color: var(--text-main);
}

.empty-desc {
  margin: 0;
  font-size: 12px;
  color: var(--text-muted);
}

/* 整页拍照识别 */
.ocr-entry {
  margin: 8px 12px 0;
}

.entry-row {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 8px;
}

.ocr-btn {
  width: 100%;
  min-height: var(--m-tap);
  border-radius: 10px;
}

/* ---------- 批量录入 ---------- */
.batch-bar {
  margin: 10px 12px 0;
  padding: 10px 12px;
  border: 1px solid var(--accent-2);
  background: var(--accent-1);
  border-radius: var(--m-radius);
}

.batch-bar-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
}

.batch-count {
  font-size: 13px;
  color: var(--text-main);
}

.batch-bar-ops {
  display: flex;
  gap: 12px;
}

.batch-link {
  border: none;
  background: transparent;
  color: var(--accent-3);
  font-family: inherit;
  font-size: 13px;
  padding: 4px 0;
  cursor: pointer;
  -webkit-tap-highlight-color: transparent;
}

/* 卡片在批量模式下左侧让出勾选位 */
.task-card.is-selected {
  border-color: var(--accent-3);
  background: var(--accent-1);
}

.task-check {
  flex: 0 0 auto;
  padding-top: 2px;
}

.check-on {
  color: var(--accent-3);
}

.check-off {
  color: var(--border-strong);
}

.task-body {
  flex: 1;
  min-width: 0;
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.batch-tip {
  margin: 0 0 14px;
  font-size: 13px;
  line-height: 1.6;
  color: var(--text-muted);
}

.batch-tip .ok {
  color: var(--accent-3);
}

.batch-hint {
  margin: -6px 0 10px;
  font-size: 12px;
  color: var(--text-muted);
}

/* 底部固定操作条：避免勾完还要滚到底部。
   高度抬到 AI 浮窗（bottom 76px + 52px = 128px）之上，
   否则浮窗会盖住右侧「批量录入」按钮点不到。 */
.batch-footer {
  position: fixed;
  left: 0;
  right: 0;
  bottom: calc(132px + env(safe-area-inset-bottom, 0px));
  z-index: 15;
  max-width: 520px;
  margin: 0 auto;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  padding: 10px 14px;
  background: var(--bg-surface);
  border-top: 1px solid var(--border-color);
  box-shadow: 0 -2px 10px rgba(0, 0, 0, 0.06);
}

.batch-footer-count {
  font-size: 13px;
  color: var(--text-main);
}

.full-width {
  width: 100%;
}

.create-form :deep(.el-form-item__label) {
  font-size: 13px;
  color: var(--text-muted);
  padding-bottom: 4px;
}

.create-form :deep(.el-input-number),
.create-form :deep(.el-date-editor) {
  width: 100%;
}

.ocr-tip {
  margin: 8px 2px 0;
  font-size: 12px;
  line-height: 1.5;
  color: var(--text-muted, #6c7a96);
}

.ocr-summary {
  margin: 0 0 10px;
  font-size: 13px;
}

.ocr-summary .ok {
  color: var(--success-color, #2ea043);
}

.ocr-summary .warn {
  color: var(--danger-color, #e5484d);
}

.ocr-row {
  border: 1px solid var(--border-color, #e4edff);
  border-radius: 10px;
  padding: 10px;
  margin-bottom: 10px;
}

.ocr-row-head {
  display: flex;
  justify-content: space-between;
  align-items: center;
  margin-bottom: 8px;
}

.ocr-room {
  font-weight: 600;
  font-size: 14px;
}

.ocr-fields {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 8px;
}

.ocr-field label {
  display: block;
  font-size: 12px;
  color: var(--text-muted, #6c7a96);
  margin-bottom: 4px;
}

.ocr-low {
  margin: 8px 0 0;
  font-size: 12px;
  color: var(--danger-color, #e5484d);
}
</style>
