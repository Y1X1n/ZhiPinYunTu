import { defineConfig } from 'vite';
import vue from '@vitejs/plugin-vue';

// 管理端 Web（PC）开发端口 5175；/api 代理到网关 http://localhost:18080（DEV_STANDARDS §2.1、§7）
// 网关默认 18080（本机 8080 常被 Steam 占用；可用 SERVER_PORT 覆盖），端口变更请同步 docs/DEV_STANDARDS.md
// 注意：server.open 必须保持 false，不得自动弹出浏览器窗口（DEV_STANDARDS §7）
export default defineConfig({
  plugins: [vue()],
  server: {
    port: 5175,
    strictPort: true,
    open: false,
    proxy: {
      '/api': {
        target: 'http://localhost:18080',
        changeOrigin: true,
      },
    },
  },
});
