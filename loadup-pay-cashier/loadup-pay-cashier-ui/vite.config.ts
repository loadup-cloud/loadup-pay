import { fileURLToPath } from 'node:url'
import { resolve } from 'node:path'
import { defineConfig, loadEnv } from 'vite'
import react from '@vitejs/plugin-react'

const root = fileURLToPath(new URL('.', import.meta.url))
export default defineConfig(({ mode }) => {
  const env = loadEnv(mode, root, 'LOADUP_')

  const target = env.LOADUP_CASHIER_API_TARGET || 'http://127.0.0.1:8091'
  return {
    base: '/',
    appType: 'mpa',
    plugins: [
      react(),
      {
        name: 'cashier-dev-routes',
        apply: 'serve',
        configureServer(server) {
          server.middlewares.use((request, _response, next) => {
            if (request.url == null) {
              next()
              return
            }
            const url = new URL(request.url, 'http://127.0.0.1')
            if (url.pathname === '/collect') request.url = `/collect.html${url.search}`
            else if (url.pathname === '/checkout') request.url = `/checkout.html${url.search}`
            next()
          })
        },
      },
    ],
    build: {
      target: 'es2022',
      rollupOptions: {
        input: {
          collect: resolve(root, 'collect.html'),
          checkout: resolve(root, 'checkout.html'),
        },
      },
    },
    server: {
      host: '127.0.0.1',
      port: 15174,
      proxy: {
        '/cashier-config.json': { target, changeOrigin: true, secure: false },
        '/api': { target, changeOrigin: true, secure: false },
      },
    },
  }
})
