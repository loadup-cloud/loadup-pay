import { createRoot } from 'react-dom/client'
import { CollectApp } from './CollectApp'
import './collect.css'

const root = document.getElementById('root')
if (root) createRoot(root).render(<CollectApp />)
