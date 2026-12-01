<template>
  <el-config-provider :locale="zhCn">
    <router-view />
  </el-config-provider>
</template>

<script setup>
// 移动端只渲染路由内容，布局由 MobileLayout 承担。
// ElConfigProvider 用于注入中文 locale（el-date-picker 的日期面板等内置文案）。
// 注意：不能用 app.use(ElementPlus, { locale })，全量注册会让主包膨胀到 1.3MB。
import zhCn from 'element-plus/es/locale/lang/zh-cn'
</script>

<style>
* {
  margin: 0;
  padding: 0;
  box-sizing: border-box;
}

<style>
* {
  margin: 0;
  padding: 0;
  box-sizing: border-box;
}

html,
body,
#app {
  height: 100%;
  font-family: -apple-system, 'PingFang SC', 'Segoe UI', sans-serif;
  background: var(--bg-main);
  color: var(--text-main);
  -webkit-tap-highlight-color: transparent;
}
</style>
