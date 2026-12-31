import { defaultClientConditions, defineConfig, loadEnv } from 'vite'
import react from '@vitejs/plugin-react'

export default defineConfig(({ mode }) => {
  const env = loadEnv(mode, '.', 'LOADUP_')
  const target = env.LOADUP_API_TARGET || 'https://admin.k8s.orb.local'
  const proxy = { target, changeOrigin: true, secure: target !== 'https://admin.k8s.orb.local' }
  return {
    plugins: [react()],
    resolve: {
      conditions: ['loadup-source', ...defaultClientConditions],
      dedupe: ['react', 'react-dom', 'react-router-dom', 'antd', '@ant-design/icons', '@ant-design/pro-components'],
    },
    server: {
      host: '127.0.0.1',
      port: 5174,
      strictPort: true,
      fs: { allow: ['.', ...['core', 'system', 'inbox'].map(name => '../../../loadup-admin/packages/' + name)] },
      proxy: { '/api': proxy, '/admin-config.json': proxy },
    },
    build: { target: 'esnext', chunkSizeWarningLimit: 700 },
  }
})
