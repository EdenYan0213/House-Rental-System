import { defineConfig } from 'vite'
import vue from '@vitejs/plugin-vue'
import legacy from '@vitejs/plugin-legacy'
import Components from 'unplugin-vue-components/vite'
import AutoImport from 'unplugin-auto-import/vite'
import { ElementPlusResolver } from 'unplugin-vue-components/resolvers'
import { resolve } from 'path'

/**
 * 员工移动端独立构建。
 * 与管理端（../frontend）完全分离：独立的端口、独立的 dist、独立的 Capacitor 工程。
 *
 * 性能说明：element-plus 必须按需引入（unplugin-vue-components）。
 * 若改回 `app.use(ElementPlus)` 全量注册 + 全量图标，主包会从 ~240KB(gzip) 涨到
 * ~415KB(gzip)，经 CF 隧道在 4G 下首屏白屏 2~4s。
 */
export default defineConfig({
  base: '/m/',
  plugins: [
    vue(),
    // element-plus 组件 / API / 指令按需自动引入（含各自 CSS）
    AutoImport({
      resolvers: [ElementPlusResolver()],
      dts: false
    }),
    Components({
      resolvers: [ElementPlusResolver()],
      dts: false
    }),
    // 兼顾飞书/微信内置 WebView（老旧 Chromium 内核不支持 ESM），
    // 缺少该插件时 Android 6~7 / iOS 11 会白屏
    legacy({
      targets: ['Android >= 6', 'iOS >= 11', 'Chrome >= 61'],
      modernPolyfills: true,
      renderLegacyChunks: true
    })
  ],
  build: {
    rollupOptions: {
      output: {
        manualChunks: {
          'vue-vendor': ['vue', 'vue-router'],
          'ep-vendor': ['element-plus', '@element-plus/icons-vue']
        }
      }
    }
  },
  resolve: {
    alias: {
      '@': resolve(process.cwd(), 'src')
    }
  },
  server: {
    host: true,
    port: 5180,
    proxy: {
      '/api': {
        target: process.env.VITE_PROXY_TARGET || 'http://localhost:8081',
        changeOrigin: true
      }
    }
  }
})
