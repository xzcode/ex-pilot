import { defineConfig } from 'vite'
import vue from '@vitejs/plugin-vue'

export default defineConfig({ plugins: [vue()], build: { sourcemap: false, license: { fileName: "third-party-licenses.md" } } })
