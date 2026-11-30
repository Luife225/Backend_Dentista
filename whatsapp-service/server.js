import express from 'express'
import cors from 'cors'
import QRCode from 'qrcode'
import pino from 'pino'
import fs from 'node:fs'
import path from 'node:path'
import makeWASocket, {
  Browsers,
  DisconnectReason,
  fetchLatestBaileysVersion,
  jidNormalizedUser,
  makeCacheableSignalKeyStore,
  useMultiFileAuthState,
} from '@whiskeysockets/baileys'

const PORT = Number(process.env.PORT || process.env.WPP_PORT || 8092)
const SESSION_DIR = process.env.WPP_SESSION_DIR || path.resolve('./.wpp_session')

const app = express()
app.use(cors())
app.use(express.json({ limit: '2mb' }))

const logger = pino({ level: 'silent' })

/**
 * CacheStore compatible con Signal Multi-Device de Baileys
 * Evita "Esperando el mensaje. Esto puede demorar un poco" en WhatsApp Desktop / Web / Móvil.
 */
function createMemoryCacheStore() {
  const store = new Map()
  return {
    get: (key) => store.get(key),
    set: (key, value) => {
      if (store.size > 2000) {
        const firstKey = store.keys().next().value
        if (firstKey !== undefined) store.delete(firstKey)
      }
      store.set(key, value)
    },
    del: (key) => {
      store.delete(key)
    },
    flushAll: () => {
      store.clear()
    },
  }
}

const msgRetryCounterCache = createMemoryCacheStore()
const userDevicesCache = createMemoryCacheStore()
const sentMessagesStore = new Map()

function rememberMessage(id, message) {
  if (!id || !message) return
  if (sentMessagesStore.size > 1000) {
    const oldest = sentMessagesStore.keys().next().value
    if (oldest !== undefined) sentMessagesStore.delete(oldest)
  }
  sentMessagesStore.set(id, message)
}

let sock = null
let isConnected = false
let connectedPhone = null
let latestQrDataUrl = null
let connectionState = 'initializing'
let reconnecting = false

async function startWhatsAppSocket() {
  if (reconnecting) return
  reconnecting = true

  try {
    fs.mkdirSync(SESSION_DIR, { recursive: true })
    const { state, saveCreds } = await useMultiFileAuthState(SESSION_DIR)
    const { version } = await fetchLatestBaileysVersion().catch(() => ({
      version: [2, 3000, 1015901307],
    }))

    connectionState = 'connecting'
    sock = makeWASocket({
      version,
      auth: {
        creds: state.creds,
        keys: makeCacheableSignalKeyStore(state.keys, logger),
      },
      logger,
      printQRInTerminal: false,
      browser: Browsers.ubuntu('Chrome'),
      syncFullHistory: false,
      markOnlineOnConnect: false,
      msgRetryCounterCache,
      userDevicesCache,
      // Indispensable para re-encriptar automáticamente cuando WhatsApp Desktop / Móvil pide retry Signal
      getMessage: async (key) => {
        if (!key?.id) return undefined
        return sentMessagesStore.get(key.id) || undefined
      },
    })

    sock.ev.on('creds.update', saveCreds)

    sock.ev.on('messages.upsert', ({ messages }) => {
      if (!Array.isArray(messages)) return
      for (const m of messages) {
        if (m?.key?.id && m?.message) {
          rememberMessage(m.key.id, m.message)
        }
      }
    })

    sock.ev.on('connection.update', async (update) => {
      const { connection, lastDisconnect, qr } = update

      if (qr) {
        try {
          latestQrDataUrl = await QRCode.toDataURL(qr, {
            margin: 2,
            width: 300,
            color: { dark: '#0f172a', light: '#ffffff' },
          })
          connectionState = 'awaiting_qr_scan'
          isConnected = false
        } catch (err) {
          console.error('[Coronyx WPP] Error generando QR:', err.message)
        }
      }

      if (connection === 'open') {
        isConnected = true
        latestQrDataUrl = null
        connectionState = 'connected'
        const rawId = sock?.user?.id || ''
        const rawLid = sock?.user?.lid || ''
        connectedPhone = rawId.split(':')[0].split('@')[0] || 'Vinculado'
        // Registrar el mapeo propio PN <-> LID para cuentas con @username (ej. @luisidk15)
        if (rawId && rawLid && sock?.signalRepository?.lidMapping?.storeLIDPNMappings) {
          try {
            await sock.signalRepository.lidMapping.storeLIDPNMappings([
              { lid: jidNormalizedUser(rawLid), pn: jidNormalizedUser(rawId) },
            ])
          } catch {}
        }
        console.log(`[Coronyx WPP v7] Conectado exitosamente al número +${connectedPhone} (LID sincronizado)`)
      }

      if (connection === 'close') {
        isConnected = false
        connectedPhone = null
        const statusCode = lastDisconnect?.error?.output?.statusCode
        const loggedOut = statusCode === DisconnectReason.loggedOut

        if (loggedOut) {
          connectionState = 'logged_out'
          latestQrDataUrl = null
          try {
            fs.rmSync(SESSION_DIR, { recursive: true, force: true })
          } catch {}
          setTimeout(() => {
            reconnecting = false
            startWhatsAppSocket()
          }, 2500)
        } else {
          connectionState = 'reconnecting'
          setTimeout(() => {
            reconnecting = false
            startWhatsAppSocket()
          }, 4000)
        }
      }
    })
  } catch (err) {
    connectionState = 'error'
    console.error('[Coronyx WPP] Error iniciando socket:', err.message)
    setTimeout(() => {
      reconnecting = false
      startWhatsAppSocket()
    }, 6000)
  } finally {
    reconnecting = false
  }
}

app.get('/health', (_req, res) => {
  res.json({ ok: true, connected: isConnected, state: connectionState })
})

app.get('/status', (_req, res) => {
  res.json({
    connected: isConnected,
    state: connectionState,
    phone: connectedPhone,
    qrDataUrl: isConnected ? null : latestQrDataUrl,
  })
})

app.post('/send', async (req, res) => {
  try {
    const { phone, message } = req.body || {}
    if (!phone || !message) {
      return res.status(400).json({ ok: false, error: 'Se requiere phone y message.' })
    }
    if (!isConnected || !sock) {
      return res.status(503).json({
        ok: false,
        error: 'WhatsApp aún no está vinculado. Escanea el código QR desde el panel de Coronyx.',
      })
    }

    const digits = String(phone).replace(/\D/g, '')
    const normalized = digits.length === 9 ? `51${digits}` : digits
    let targetJid = `${normalized}@s.whatsapp.net`

    // Resolver el JID canónico y sincronizar dispositivos vinculados del destinatario antes de encriptar
    try {
      const lookup = await sock.onWhatsApp(normalized)
      if (Array.isArray(lookup) && lookup.length > 0) {
        if (lookup[0].exists === false) {
          return res.status(404).json({
            ok: false,
            error: `El número +${normalized} no tiene cuenta activa de WhatsApp.`,
          })
        }
        if (lookup[0].jid) {
          targetJid = lookup[0].jid
        }
      }
    } catch {
      // Si la consulta previa demora, continúa con el JID estándar
    }

    const content = { text: String(message) }
    // Pre-registrar contenido para atender reintentos instantáneos de WhatsApp Desktop / Web
    const sent = await sock.sendMessage(targetJid, content)
    if (sent?.key?.id) {
      rememberMessage(sent.key.id, sent.message || { conversation: String(message) })
    }

    return res.json({
      ok: true,
      to: targetJid,
      messageId: sent?.key?.id || null,
      sentAt: new Date().toISOString(),
    })
  } catch (err) {
    console.error('[Coronyx WPP] Error enviando mensaje:', err.message)
    return res.status(500).json({ ok: false, error: err.message })
  }
})

app.post('/logout', async (_req, res) => {
  try {
    if (sock) {
      await sock.logout().catch(() => {})
    }
  } catch {}
  isConnected = false
  connectedPhone = null
  latestQrDataUrl = null
  msgRetryCounterCache.flushAll()
  userDevicesCache.flushAll()
  sentMessagesStore.clear()
  try {
    fs.rmSync(SESSION_DIR, { recursive: true, force: true })
  } catch {}
  setTimeout(() => startWhatsAppSocket(), 1500)
  res.json({ ok: true })
})

app.listen(PORT, '0.0.0.0', () => {
  console.log(`[Coronyx WPP Bridge] Escuchando en http://127.0.0.1:${PORT}`)
  startWhatsAppSocket()
})
