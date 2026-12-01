import { createApp } from 'vue'
import App from './App.vue'
import router from './router'
import { Capacitor } from '@capacitor/core'
import { App as CapacitorApp } from '@capacitor/app'
// 按需模式下组件样式由 unplugin-vue-components 自动注入，不要再全量引入
// 'element-plus/dist/index.css'（那会把所有组件 CSS 打包回来，gzip 涨 ~47KB）
// 函数式 API（ElMessage / ElMessageBox）不走模板解析，需要手动引样式
import 'element-plus/theme-chalk/el-message.css'
import 'element-plus/theme-chalk/el-message-box.css'
import { ElMessage } from 'element-plus'
import './styles/theme.css'
import { initTheme, applyThemePreference } from './utils/theme'
import { initMobilePush } from './utils/mobilePush'
import { setupElementIcons } from './utils/elementIcons'

applyThemePreference(initTheme())

const app = createApp(App)
// 组件由 unplugin-vue-components 按需引入；中文 locale 在 App.vue 里用
// <el-config-provider> 注入（不能用 app.use(ElementPlus)，那会把全量组件打包回来）
// 图标仅注册实际用到的，全量注册 1000+ 个是主包膨胀主因
setupElementIcons(app)
app.use(router)

initMobilePush(router)

// Android 返回键：根页面双击退出，其余页面后退
if (Capacitor.isNativePlatform()) {
  const rootPaths = new Set(['/mobile/home', '/login'])
  let lastBackPressAt = 0

  CapacitorApp.addListener('backButton', ({ canGoBack }) => {
    const current = router.currentRoute.value.path || ''
    if (canGoBack && !rootPaths.has(current)) {
      router.back()
      return
    }

    const now = Date.now()
    if (now - lastBackPressAt < 1800) {
      CapacitorApp.exitApp()
      return
    }

    lastBackPressAt = now
    ElMessage({ message: '再按一次返回键退出应用', type: 'warning', duration: 1500 })
  })
}

app.mount('#app')
