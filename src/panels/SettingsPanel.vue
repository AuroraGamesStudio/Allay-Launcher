<template>
  <div class="panel-settings">
    <div class="card settings-card">
      <div class="title-xl">{{ t('settings.title') }}</div>

      <!-- 界面语言 -->
      <div class="muted label">{{ t('settings.language') }}</div>
      <ComboBox
        class="full"
        :ItemsSource="LOCALES"
        DisplayMemberPath="native"
        SelectedValuePath="id"
        :SelectedValue="language"
        @SelectionChanged="onLanguageSel"
      />
      <div class="muted hint">{{ t('settings.languageHint') }}</div>

      <div class="divider"></div>

      <div class="muted label">{{ t('settings.gameDir') }}</div>
      <div class="row">
        <TextBox class="grow" :Text="minecraftRoot" @update:Text="minecraftRoot = $event" />
        <Button class="dir-browse" :Content="t('common.browse')" @Click="browseRoot" />
      </div>
      <div v-if="isAndroid" class="muted hint">{{ t('settings.gameDirAndroidHint') }}</div>
      <div v-if="isAndroid" class="row" style="margin-top:8px">
        <Button :Content="t('settings.grantAllFiles')" @Click="requestAllFiles" />
      </div>

      <template v-if="!isAndroid">
        <div class="muted label">{{ t('settings.javaPath') }}</div>
        <div class="row">
          <TextBox class="grow" :Text="javaPath" :PlaceholderText="t('settings.javaPlaceholder')" @update:Text="javaPath = $event" />
          <Button :Content="t('common.browse')" @Click="browseJava" />
        </div>

        <CheckBox
          class="opt"
          :IsChecked="autoInstallJava"
          :Content="t('settings.autoJava')"
          @update:IsChecked="autoInstallJava = $event"
        />
        <div class="muted hint">{{ t('settings.autoJavaHint') }}</div>
      </template>

      <div class="muted" style="margin:18px 0 6px">
        {{ t('settings.maxMemory') }}：<span class="mem-value">{{ maxMemory }} MB</span>
      </div>
      <Slider
        class="mem-slider"
        :Value="maxMemory"
        Minimum="512"
        Maximum="32768"
        StepFrequency="512"
        @update:Value="onMemoryInput"
      />

      <div class="divider"></div>

      <CheckBox class="opt" :IsChecked="useMirror" :Content="t('settings.useMirror')" @update:IsChecked="useMirror = $event" />
      <CheckBox class="opt" :IsChecked="versionIsolation" :Content="t('settings.versionIsolation')" @update:IsChecked="versionIsolation = $event" />
      <CheckBox class="opt" :IsChecked="memoryOptimize" :Content="t('settings.memoryOptimize')" @update:IsChecked="memoryOptimize = $event" />
      <div class="muted hint">{{ t('settings.memoryOptimizeHint') }}</div>

      <div class="divider"></div>

      <div class="muted label">{{ t('settings.downloadConcurrency') }}：<span class="mem-value">{{ downloadConcurrency }}</span></div>
      <Slider
        class="mem-slider"
        :Value="downloadConcurrency"
        Minimum="1"
        Maximum="8"
        StepFrequency="1"
        @update:Value="downloadConcurrency = Number($event)"
      />
      <div class="muted hint">{{ t('settings.downloadConcurrencyHint') }}</div>

      <div class="divider"></div>

      <!-- AI 报错解读 -->
      <CheckBox class="opt" :IsChecked="aiErrorAnalysis" :Content="t('settings.aiAnalysis')" @update:IsChecked="aiErrorAnalysis = $event" />
      <div class="muted hint">{{ t('settings.aiAnalysisHint') }}</div>

      <div class="divider"></div>

      <template v-if="!isAndroid">
        <div class="muted label">{{ t('settings.clientId') }}</div>
        <TextBox class="full" :Text="clientId" PlaceholderText="Azure application (client) ID" @update:Text="clientId = $event" />
      </template>

      <Button
        class="save-btn"
        Style="AccentButtonStyle"
        HorizontalAlignment="Left"
        :Content="t('settings.save')"
        @Click="save"
      />
      <div class="muted status">{{ status }}</div>

      <div class="divider"></div>

      <!-- 启动器更新（更新源内置，无需配置） -->
      <div class="muted label">{{ t('update.title') }}</div>
      <div class="kv"><span class="muted">{{ t('update.current') }}</span><span>{{ appVersion || '—' }}</span></div>
      <div class="muted hint">{{ t('update.builtin') }}</div>

      <div class="row" style="margin-top:10px">
        <Button
          Style="AccentButtonStyle"
          :IsEnabled="!updateBusy"
          :Content="updateBusy ? t('update.checking') : t('update.check')"
          @Click="checkUpdate"
        />
      </div>

      <div v-if="updateResult" class="notice" :class="{ accent: updateResult.hasUpdate }">
        <span class="dot"></span>
        <span v-if="updateResult.success === false">{{ updateResult.error }}</span>
        <span v-else-if="updateResult.platformAvailable === false">{{ t('update.platformUnavailable') }}</span>
        <span v-else-if="updateResult.hasUpdate">{{ t('update.available', { v: updateResult.latest }) }}</span>
        <span v-else>{{ t('update.upToDate') }}</span>
      </div>

      <div v-if="updateResult && updateResult.hasUpdate" style="margin-top:12px">
        <div v-if="updateResult.notes" class="pre-wrap muted notes">{{ updateResult.notes }}</div>
        <div class="row" style="margin-top:10px">
          <Button
            Style="AccentButtonStyle"
            :IsEnabled="!updateBusy"
            :Content="updateBusy ? t('update.downloading') : t('update.download')"
            @Click="downloadUpdate"
          />
          <Button
            :IsEnabled="!updateBusy && !!updateFile"
            :Content="isAndroid ? t('update.installApk') : t('update.install')"
            @Click="installUpdate"
          />
        </div>
        <div v-if="updateProgress" class="muted hint">{{ updateProgress }}</div>
      </div>
    </div>
  </div>
</template>

<script setup>
import { ref, watch, onMounted, onUnmounted } from 'vue'
import { store, persistSettings } from '../store/index.js'
import { t, LOCALES } from '../i18n.js'

const minecraftRoot = ref(store.settings.minecraftRoot || '')
const javaPath = ref(store.settings.javaPath || '')
const maxMemory = ref(store.settings.maxMemoryMb || 2048)
const useMirror = ref(store.settings.useMirror ?? true)
const versionIsolation = ref(store.settings.versionIsolation ?? true)
const memoryOptimize = ref(store.settings.memoryOptimizeOnLaunch === true)
const clientId = ref(store.settings.microsoftClientId || '')
const language = ref(store.settings.language || 'zh-CN')
const autoInstallJava = ref(store.settings.autoInstallJava !== false)
const aiErrorAnalysis = ref(store.settings.aiErrorAnalysis !== false)
const downloadConcurrency = ref(store.settings.downloadConcurrency || 3)
const status = ref('')

/* ---------------- 启动器更新（更新源内置） ---------------- */
const isAndroid = typeof window !== 'undefined' && window.__PLATFORM === 'android'
const appVersion = ref('')
const updateBusy = ref(false)
const updateResult = ref(null)
const updateFile = ref('')
const updateProgress = ref('')
let offInstallProgress = null

onMounted(async () => {
  try {
    appVersion.value = (await window.electronAPI?.getAppVersion?.()) || ''
  } catch {
    /* 忽略 */
  }
  // Android：游戏目录固定为应用内部目录，显示真实路径（只读）
  if (isAndroid) {
    try {
      const root = await window.electronAPI?.getMinecraftRoot?.()
      if (root) minecraftRoot.value = root
    } catch {
      /* 忽略 */
    }
  }
  try {
    offInstallProgress = window.electronAPI?.onInstallProgress?.((p) => {
      if (p && p.message) updateProgress.value = p.message
    })
  } catch {
    /* 忽略 */
  }
})

onUnmounted(() => {
  if (typeof offInstallProgress === 'function') offInstallProgress()
})

async function checkUpdate() {
  updateBusy.value = true
  updateProgress.value = ''
  updateFile.value = ''
  try {
    updateResult.value = (await window.electronAPI?.checkUpdate?.()) || { success: false, error: '检查更新失败' }
  } catch (e) {
    updateResult.value = { success: false, error: String(e?.message || e) }
  } finally {
    updateBusy.value = false
  }
}

async function downloadUpdate() {
  const r = updateResult.value
  if (!r || !r.hasUpdate) return
  updateBusy.value = true
  updateProgress.value = t('update.downloading')
  try {
    const res = await window.electronAPI?.downloadUpdate?.({
      url: r.url,
      sha1: r.sha1,
      size: r.size,
      version: r.latest
    })
    if (res && res.success === false) {
      updateResult.value = { ...r, success: false, error: res.error || '下载失败' }
    } else {
      updateFile.value = res?.file || ''
    }
  } catch (e) {
    updateResult.value = { ...r, success: false, error: String(e?.message || e) }
  } finally {
    updateBusy.value = false
    updateProgress.value = ''
  }
}

async function installUpdate() {
  if (!updateFile.value) return
  try {
    await window.electronAPI?.installUpdate?.(updateFile.value)
  } catch (e) {
    updateResult.value = { ...(updateResult.value || {}), success: false, error: String(e?.message || e) }
  }
}

watch(maxMemory, (v) => {
  const clamped = Math.min(32768, Math.max(512, Math.round(v / 512) * 512))
  if (clamped !== v) maxMemory.value = clamped
})

/** CheckBox 的 IsChecked 可能以字符串形式回传，统一转成布尔 */
function toBool(v) {
  return v === true || v === 'true'
}

/** 内存滑块：按 512MB 步进吸附 */
function onMemoryInput(v) {
  const n = Number(v)
  if (Number.isFinite(n)) maxMemory.value = n
}

/** 下载并发数变更即时生效（Android） */
watch(downloadConcurrency, (n) => {
  window.electronAPI?.setDownloadConcurrency?.(Math.max(1, Math.min(8, n)))
})

/** 语言即时生效（无需点保存） */
async function onLanguageSel(e) {
  const item = e && Array.isArray(e.AddedItems) ? e.AddedItems[0] : undefined
  const id = item && typeof item === 'object' ? item.id : item
  if (!id || id === language.value) return
  language.value = id
  await persistSettings({ language: id })
}

async function browseRoot() {
  try {
    const dir = isAndroid
      ? await window.electronAPI?.pickDirectory?.(minecraftRoot.value || '')
      : await window.electronAPI?.openDirectoryPicker()
    if (dir) minecraftRoot.value = Array.isArray(dir) ? dir[0] : dir
  } catch (e) {
    status.value = String(e?.message || e)
  }
}

async function requestAllFiles() {
  try {
    await window.electronAPI?.requestAllFilesAccess?.()
  } catch (e) {
    status.value = String(e?.message || e)
  }
}
async function browseJava() {
  const files = await window.electronAPI?.openFilePicker([{ name: 'Java', extensions: ['exe'] }])
  if (files && files.length) javaPath.value = files[0]
}

async function save() {
  // Android：先校验游戏目录可写，失败直接提示原因，不写入设置
  if (isAndroid) {
    try {
      const r = await window.electronAPI?.setMinecraftRoot?.(minecraftRoot.value || '')
      if (r && r.success === false) {
        status.value = r.error || t('settings.saveFailed')
        return
      }
      if (r && r.path) minecraftRoot.value = r.path
    } catch (e) {
      status.value = String(e?.message || e)
      return
    }
  }
  const ok = await persistSettings({
    language: language.value,
    minecraftRoot: minecraftRoot.value,
    javaPath: javaPath.value || null,
    maxMemoryMb: maxMemory.value,
    useMirror: useMirror.value,
    versionIsolation: versionIsolation.value,
    memoryOptimizeOnLaunch: memoryOptimize.value,
    microsoftClientId: clientId.value,
    autoInstallJava: autoInstallJava.value,
    aiErrorAnalysis: aiErrorAnalysis.value,
    downloadConcurrency: downloadConcurrency.value
  })
  status.value = ok === false ? t('settings.saveFailed') : t('settings.saved')
}
</script>

<style scoped>
.panel-settings { height: 100%; overflow-y: auto; }
.settings-card {
  max-width: 720px;
  display: flex;
  flex-direction: column;
}
.title-xl { color: var(--text-primary); }
.label { margin: 16px 0 6px; color: var(--text-secondary); }
.hint { font-size: 11px; margin-top: 4px; color: var(--text-tertiary, var(--text-secondary)); }
.row { display: flex; gap: 8px; align-items: center; }
.row :deep(.dir-browse) { flex: 0 0 auto; white-space: nowrap; }
.grow { flex: 1; min-width: 0; }
.full { width: 100%; }
.opt { margin-top: 12px; }
.mem-value { color: var(--text-primary); }
.mem-slider { width: 100%; }
.save-btn { margin-top: 24px; }
.status { font-size: 12px; margin-top: 18px; word-break: break-all; color: var(--text-secondary); }
.divider {
  height: 1px;
  background: var(--stroke-divider, #ffffff14);
  margin: 22px 0 4px;
}
.muted { color: var(--text-secondary); }
.kv { display: flex; gap: 12px; font-size: 13px; padding: 6px 0; border-bottom: 1px solid var(--border); }
.kv > .muted { min-width: 120px; }
.notice {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-top: 12px;
  padding: 10px 12px;
  border-radius: 8px;
  background: var(--surface-alt, #ffffff0a);
  font-size: 12px;
}
.notice.accent { background: color-mix(in srgb, var(--accent) 14%, transparent); }
.notice .dot { width: 6px; height: 6px; border-radius: 50%; background: var(--accent); flex: 0 0 auto; }
.pre-wrap { white-space: pre-wrap; word-break: break-word; }
.notes { font-size: 12px; line-height: 1.7; }
</style>
