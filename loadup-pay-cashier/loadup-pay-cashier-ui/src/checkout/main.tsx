import { createRoot } from 'react-dom/client'
import { CheckoutApp } from './CheckoutApp'
import './checkout.css'

const root = document.getElementById('root')
if (root) createRoot(root).render(<CheckoutApp />)
