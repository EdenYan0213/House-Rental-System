import { defineConfig } from 'vite'
import vue from '@vitejs/plugin-vue'
import legacy from '@vitejs/plugin-legacy'
import { resolve } from 'path'

/**
 * 员工移动端独立构建。
 * 与管理端（../frontend）完全分离：独立的端口、独立的 dist、独立的 Capacitor 工程。
 */
export default defineConfig({
  base: '/m/',
  plugins: [
    vue(),
    // 兼顾飞书/微信内置 WebView（老旧 Chromium 内核不支持 ESM），
    // 缺少该插件时 Android 6~7 / iOS 11 会白屏
    legacy({
      targets: ['Android >= 6', 'iOS >= 11', 'Chrome >= 61'],
      modernPolyfills: true,
      renderLegacyChunks: true
    })
  ],
  resolve: {
    alias: {
      '@': resolve(__dirname, 'src')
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
