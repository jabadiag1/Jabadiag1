package com.jabadiag.app

import android.Manifest
import android.app.Activity
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothSocket
import android.content.pm.PackageManager
import android.content.Intent
import android.provider.Settings
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.widget.*
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID
import kotlin.concurrent.thread

class MainActivity : Activity() {
    private val spp = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")
    private var socket: BluetoothSocket? = null
    private var input: InputStream? = null
    private var output: OutputStream? = null
    private lateinit var status: TextView
    private lateinit var results: TextView
    private lateinit var devices: Spinner
    private lateinit var adapter: ArrayAdapter<String>
    private val paired = mutableListOf<BluetoothDevice>()
    private lateinit var dashboard: DashboardView
    @Volatile private var monitoring = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        buildScreen()
        requestBtPermission()
    }

    private fun buildScreen() {
        val navy = 0xFF071A2B.toInt()
        val blue = 0xFF087EBD.toInt()
        val white = 0xFFFFFFFF.toInt()
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(24, 28, 24, 20)
            setBackgroundColor(navy)
        }
        val title = TextView(this).apply {
            text = "JabaDiag"
            textSize = 30f
            setTextColor(white)
            gravity = Gravity.CENTER
        }
        val subtitle = TextView(this).apply {
            text = "DIAGNOSIS OBD2 · BETA 0.1"
            textSize = 12f
            setTextColor(0xFF8CCBEA.toInt())
            gravity = Gravity.CENTER
        }
        status = TextView(this).apply {
            text = "Estado: sin conectar"
            textSize = 16f
            setTextColor(white)
            setPadding(0, 24, 0, 12)
        }
        devices = Spinner(this)
        adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, mutableListOf("Busca dispositivos vinculados"))
        devices.adapter = adapter
        layout.addView(title)
        layout.addView(subtitle)
        layout.addView(status)
        dashboard = DashboardView()
        layout.addView(dashboard, LinearLayout.LayoutParams(-1, 330))
        layout.addView(devices)
        layout.addView(actionButton("Abrir ajustes Bluetooth y vincular", blue) { openBluetoothSettings() })
        layout.addView(actionButton("Buscar ELM327 vinculado", blue) { loadPaired() })
        layout.addView(actionButton("Conectar", blue) { connectSelected() })
        layout.addView(actionButton("Leer averías (DTC)", blue) { readCodes() })
        layout.addView(actionButton("Borrar averías", 0xFF9B4A37.toInt()) {
            runCommand("04") { "Orden de borrado enviada. Comprueba de nuevo los códigos y confirma que la causa esté reparada." }
        })
        layout.addView(actionButton("Datos en directo", blue) { readLiveData() })
        layout.addView(actionButton("Iniciar / detener monitorización", 0xFF146B58.toInt()) { toggleMonitoring() })
        layout.addView(actionButton("Identificación del vehículo (VIN)", blue) {
            runCommand("0902") { raw -> "Respuesta de identificación VIN (si la ECU la admite):\\n$raw\\n\\nSi no aparece el VIN, puede que el vehículo o el adaptador no admitan esta consulta." }
        })
        layout.addView(actionButton("Funciones avanzadas y servicios", 0xFF31566F.toInt()) {
            show("JABADIAG ADVANCED — EN DESARROLLO\\n\\nDiagnosis de ABS, airbag, caja de cambios y confort.\\nServicios EPB/frenos, purgado ABS, aceite, batería, DPF y ángulo de dirección.\\nPruebas de actuadores, adaptaciones y codificación.\\n\\nEstas funciones requieren protocolos y hardware compatibles. El ELM327 genérico no puede ejecutarlas de forma universal. Se habilitarán por marca, modelo e interfaz después de validarlas.")
        })
        results = TextView(this).apply {
            text = "Conecta un adaptador ELM327 Bluetooth clásico previamente vinculado desde los ajustes del teléfono.\n\nLa lectura depende del protocolo y de las funciones que admita el vehículo."
            textSize = 14f
            setTextColor(white)
            setPadding(0, 20, 0, 0)
        }
        val scroll = ScrollView(this).apply { addView(results) }
        layout.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(layout)
    }

    private fun actionButton(label: String, color: Int, action: () -> Unit): Button =
        Button(this).apply {
            text = label
            setTextColor(-1)
            setBackgroundColor(color)
            isAllCaps = false
            setOnClickListener { action() }
        }

    private fun requestBtPermission() {
        if (Build.VERSION.SDK_INT >= 31 &&
            checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN), 41)
        }
    }

    private fun openBluetoothSettings() {
        try {
            startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
            show("En Ajustes Bluetooth, vincula el ELM327. Después vuelve a JabaDiag; actualizaremos la lista.")
        } catch (e: Exception) {
            show("No se pudieron abrir los ajustes Bluetooth: ${e.message}")
        }
    }

    override fun onResume() {
        super.onResume()
        if (Build.VERSION.SDK_INT < 31 || checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED) {
            loadPaired()
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 41 && grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
            loadPaired()
        } else if (requestCode == 41) {
            show("Hace falta permitir Dispositivos cercanos para detectar el ELM327.")
        }
    }

    private fun loadPaired() {
        try {
            val bt = BluetoothAdapter.getDefaultAdapter()
            if (bt == null) { show("Este teléfono no dispone de Bluetooth."); return }
            paired.clear()
            paired.addAll(bt.bondedDevices ?: emptySet())
            val names = paired.map { "${it.name ?: "Dispositivo"}  ·  ${it.address}" }
            adapter.clear()
            adapter.addAll(if (names.isEmpty()) listOf("No hay dispositivos vinculados") else names)
            adapter.notifyDataSetChanged()
            show("Dispositivos vinculados encontrados: ${paired.size}. Si no aparece el ELM327, vincúlalo primero en Ajustes > Bluetooth.")
        } catch (e: SecurityException) { show("Permiso Bluetooth pendiente. Concede el permiso y vuelve a intentarlo.") }
    }

    private fun connectSelected() {
        if (paired.isEmpty()) { loadPaired(); return }
        val index = devices.selectedItemPosition
        if (index !in paired.indices) { show("Selecciona un adaptador Bluetooth vinculado."); return }
        val device = paired[index]
        status.text = "Estado: conectando…"
        thread {
            try {
                val s = device.createRfcommSocketToServiceRecord(spp)
                s.connect()
                socket = s
                input = s.inputStream
                output = s.outputStream
                val init = command("ATZ")
                command("ATE0")
                command("ATL0")
                command("ATS0")
                command("ATH0")
                runOnUiThread {
                    status.text = "Estado: conectado a ${device.name ?: "ELM327"}"
                    results.text = "Adaptador conectado.\nInicialización: ${init.trim()}\n\nPulsa «Leer averías (DTC)»."
                }
            } catch (e: Exception) {
                runOnUiThread {
                    status.text = "Estado: error de conexión"
                    results.text = "No se pudo conectar: ${e.message}\n\nComprueba que sea Bluetooth clásico SPP, que esté vinculado y que ningún otro programa lo esté usando."
                }
            }
        }
    }



    private fun toggleMonitoring() {
        if (monitoring) {
            monitoring = false
            status.text = "Estado: monitorización detenida"
            return
        }
        if (socket?.isConnected != true) {
            show("Primero conecta el adaptador ELM327.")
            return
        }
        monitoring = true
        status.text = "Estado: monitorizando datos…"
        thread(name = "JabaDiagLive") {
            while (monitoring && socket?.isConnected == true) {
                try {
                    val rpm = decodeLivePid("010C", command("010C"))?.substringBefore(" ")?.toFloatOrNull()
                    val speed = decodeLivePid("010D", command("010D"))?.substringBefore(" ")?.toFloatOrNull()
                    val coolant = decodeLivePid("0105", command("0105"))?.substringBefore(" ")?.toFloatOrNull()
                    runOnUiThread {
                        if (monitoring) {
                            dashboard.update(rpm, speed, coolant)
                            status.text = "Estado: monitorización activa"
                            results.text = "MONITORIZACIÓN EN DIRECTO\nRPM: ${rpm?.toInt()?.toString() ?: "—"}\nVelocidad: ${speed?.toInt()?.toString() ?: "—"} km/h\nRefrigerante: ${coolant?.toInt()?.toString() ?: "—"} °C\n\nLa frecuencia y los parámetros dependen de la ECU y del adaptador."
                        }
                    }
                } catch (e: Exception) {
                    runOnUiThread { if (monitoring) results.text = "Lectura interrumpida: ${e.message}" }
                }
                try { Thread.sleep(700) } catch (_: InterruptedException) {}
            }
            runOnUiThread { if (!monitoring) status.text = "Estado: conectado" }
        }
    }

    private inner class DashboardView : View(this@MainActivity) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private var rpm = 0f
        private var speed = 0f
        private var coolant = 0f
        private var hasRpm = false
        private var hasSpeed = false
        private var hasCoolant = false
        private val history = ArrayDeque<Float>()
        private val grid = 0xFF24445B.toInt()
        private val muted = 0xFF91AEC1.toInt()
        private val cyan = 0xFF36C5F0.toInt()
        private val green = 0xFF35D49A.toInt()
        private val amber = 0xFFFFB84D.toInt()
        private val red = 0xFFFF5F68.toInt()

        fun update(r: Float?, s: Float?, t: Float?) {
            if (r != null) { rpm = r; hasRpm = true; history.addLast(r) }
            if (s != null) { speed = s; hasSpeed = true }
            if (t != null) { coolant = t; hasCoolant = true }
            while (history.size > 90) history.removeFirst()
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val w = width.toFloat()
            val h = height.toFloat()
            paint.style = Paint.Style.FILL
            paint.color = 0xFF0A2032.toInt()
            canvas.drawRoundRect(RectF(0f, 0f, w, h), 22f, 22f, paint)
            paint.color = 0xFF12334A.toInt()
            canvas.drawRoundRect(RectF(1f, 1f, w - 1f, h * 0.53f), 22f, 22f, paint)
            paint.color = 0xFF8CBCE0.toInt()
            paint.textSize = 10f
            paint.typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.BOLD)
            paint.textAlign = Paint.Align.LEFT
            canvas.drawText("LIVE DATA  /  MOTOR", 18f, 20f, paint)

            val cy = h * 0.285f
            val radius = minOf(w / 7.0f, h * 0.165f)
            drawGauge(canvas, w * 0.19f, cy, radius, "RPM", if (hasRpm) rpm / 1000f else 0f, 0f, 8f,
                if (hasRpm) rpm.toInt().toString() else "—", "rpm", cyan, 6.5f)
            drawGauge(canvas, w * 0.50f, cy, radius, "VELOCIDAD", speed, 0f, 240f,
                if (hasSpeed) speed.toInt().toString() else "—", "km/h", green, 200f)
            drawGauge(canvas, w * 0.81f, cy, radius, "REFRIGERANTE", coolant, 0f, 120f,
                if (hasCoolant) coolant.toInt().toString() else "—", "°C",
                if (coolant >= 105f) red else if (coolant >= 95f) amber else cyan, 95f)

            val left = 20f
            val right = w - 20f
            val top = h * 0.64f
            val bottom = h - 28f
            paint.style = Paint.Style.FILL
            paint.color = 0xFFB7D7E8.toInt()
            paint.textSize = 11f
            paint.typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.BOLD)
            canvas.drawText("RÉGIMEN DEL MOTOR", left, top - 15f, paint)
            paint.textAlign = Paint.Align.RIGHT
            paint.color = muted
            paint.textSize = 10f
            canvas.drawText(if (hasRpm) rpm.toInt().toString() + " rpm" else "ESPERANDO DATOS", right, top - 15f, paint)
            paint.textAlign = Paint.Align.LEFT

            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 1f
            paint.color = grid
            for (i in 0..4) {
                val y = top + (bottom - top) * i / 4f
                canvas.drawLine(left, y, right, y, paint)
                paint.style = Paint.Style.FILL
                paint.textSize = 8f
                paint.color = muted
                canvas.drawText((8000 - i * 2000).toString(), left + 2f, y - 3f, paint)
                paint.style = Paint.Style.STROKE
                paint.color = grid
            }
            for (i in 0..6) {
                val x = left + (right - left) * i / 6f
                canvas.drawLine(x, top, x, bottom, paint)
            }
            val points = history.toList()
            if (points.size > 1) {
                val path = android.graphics.Path()
                val fill = android.graphics.Path()
                points.forEachIndexed { i, value ->
                    val x = left + (right - left) * i / (points.size - 1).toFloat()
                    val y = bottom - (value.coerceIn(0f, 8000f) / 8000f) * (bottom - top)
                    if (i == 0) { path.moveTo(x, y); fill.moveTo(x, bottom); fill.lineTo(x, y) }
                    else { path.lineTo(x, y); fill.lineTo(x, y) }
                }
                fill.lineTo(right, bottom)
                fill.close()
                paint.style = Paint.Style.FILL
                paint.color = 0x4436C5F0
                canvas.drawPath(fill, paint)
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = 3.2f
                paint.strokeCap = Paint.Cap.ROUND
                paint.color = cyan
                canvas.drawPath(path, paint)
                val lastY = bottom - (points.last().coerceIn(0f, 8000f) / 8000f) * (bottom - top)
                paint.style = Paint.Style.FILL
                paint.color = 0xFFFFFFFF.toInt()
                canvas.drawCircle(right, lastY, 4.5f, paint)
            } else {
                paint.style = Paint.Style.FILL
                paint.textAlign = Paint.Align.CENTER
                paint.color = muted
                paint.textSize = 11f
                canvas.drawText("Inicia la monitorización para dibujar la gráfica", w / 2f, (top + bottom) / 2f, paint)
                paint.textAlign = Paint.Align.LEFT
            }
        }

        private fun drawGauge(canvas: Canvas, cx: Float, cy: Float, r: Float, label: String,
                              value: Float, min: Float, max: Float, number: String, unit: String,
                              accent: Int, warningAt: Float) {
            val oval = RectF(cx-r, cy-r, cx+r, cy+r)
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 8f
            paint.strokeCap = Paint.Cap.ROUND
            paint.color = 0xFF29485D.toInt()
            canvas.drawArc(oval, 135f, 270f, false, paint)
            val fraction = ((value - min) / (max - min)).coerceIn(0f, 1f)
            paint.color = accent
            canvas.drawArc(oval, 135f, 270f * fraction, false, paint)
            paint.strokeWidth = 1.4f
            paint.strokeCap = Paint.Cap.BUTT
            for (i in 0..20) {
                val angle = Math.toRadians((135.0 + i * 13.5))
                val inner = r - if (i % 5 == 0) 12f else 7f
                val outer = r - 2f
                val x1 = cx + kotlin.math.cos(angle).toFloat() * inner
                val y1 = cy + kotlin.math.sin(angle).toFloat() * inner
                val x2 = cx + kotlin.math.cos(angle).toFloat() * outer
                val y2 = cy + kotlin.math.sin(angle).toFloat() * outer
                paint.color = if (i % 5 == 0) 0xFFB5D3E2.toInt() else 0xFF52748A.toInt()
                canvas.drawLine(x1, y1, x2, y2, paint)
            }
            paint.style = Paint.Style.FILL
            paint.textAlign = Paint.Align.CENTER
            paint.typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.BOLD)
            paint.textSize = 9f
            paint.color = muted
            canvas.drawText(label, cx, cy-r-12f, paint)
            paint.textSize = if (number.length > 5) 16f else 21f
            paint.color = 0xFFFFFFFF.toInt()
            canvas.drawText(number, cx, cy+5f, paint)
            paint.textSize = 9f
            paint.color = accent
            canvas.drawText(unit, cx, cy+19f, paint)
            paint.textAlign = Paint.Align.LEFT
        }
    }

    private fun readLiveData() {
        if (socket?.isConnected != true) { show("Primero conecta el adaptador ELM327."); return }
        status.text = "Estado: leyendo datos en directo…"
        thread {
            try {
                val queries = listOf(
                    "RPM" to "010C",
                    "Velocidad" to "010D",
                    "Temperatura refrigerante" to "0105",
                    "Temperatura admisión" to "010F",
                    "Presión colector (MAP)" to "010B",
                    "Posición acelerador" to "0111",
                    "Caudal aire (MAF)" to "0110"
                )
                val lines = mutableListOf<String>()
                for ((name, pid) in queries) {
                    val raw = command(pid)
                    val value = decodeLivePid(pid, raw)
                    lines.add("$name: " + (value ?: "No disponible"))
                }
                runOnUiThread {
                    status.text = "Estado: conectado"
                    results.text = "DATOS EN DIRECTO\n\n" + lines.joinToString("\n") +
                        "\n\nLos parámetros disponibles dependen del vehículo y de la ECU. Son datos OBD2 genéricos, no una lectura de todos los módulos."
                }
            } catch (e: Exception) {
                runOnUiThread { status.text = "Estado: error de lectura"; results.text = "No se pudieron leer los datos: " + e.message }
            }
        }
    }

    private fun decodeLivePid(pid: String, raw: String): String? {
        val clean = raw.uppercase().replace(Regex("[^0-9A-F]"), "")
        val marker = "41" + pid.substring(2)
        val start = clean.indexOf(marker)
        if (start < 0) return null
        val data = clean.substring(start + marker.length)
        fun byteAt(index: Int): Int? =
            if (data.length >= index + 2) data.substring(index, index + 2).toIntOrNull(16) else null
        return when (pid) {
            "010C" -> {
                val a = byteAt(0) ?: return null
                val b = byteAt(2) ?: return null
                ((a * 256 + b) / 4).toString() + " rpm"
            }
            "010D" -> (byteAt(0) ?: return null).toString() + " km/h"
            "0105" -> ((byteAt(0) ?: return null) - 40).toString() + " °C"
            "010F" -> ((byteAt(0) ?: return null) - 40).toString() + " °C"
            "010B" -> (byteAt(0) ?: return null).toString() + " kPa"
            "0111" -> "%.1f".format((byteAt(0) ?: return null) * 100.0 / 255.0) + " %"
            "0110" -> {
                val a = byteAt(0) ?: return null
                val b = byteAt(2) ?: return null
                "%.2f".format((a * 256 + b) / 100.0) + " g/s"
            }
            else -> null
        }
    }

    private fun readCodes() {
        runCommand("03") { raw ->
            val codes = decodeDtc(raw)
            if (codes.isEmpty()) "Respuesta: $raw\n\nNo se han detectado códigos de avería genéricos confirmados en esta respuesta. Esto NO significa que todos los módulos estén libres de fallos."
            else "Códigos detectados:\n\n" + codes.joinToString("\n") { "$it — ${description(it)}" } +
                "\n\nLectura OBD2 genérica de la ECU que responde; no es un escaneo completo de módulos VAG."
        }
    }

    private fun runCommand(cmd: String, format: (String) -> String) {
        if (socket?.isConnected != true) { show("Primero conecta el adaptador ELM327."); return }
        status.text = "Estado: leyendo…"
        thread {
            try {
                val response = command(cmd)
                val message = format(response)
                runOnUiThread { status.text = "Estado: conectado"; results.text = message }
            } catch (e: Exception) {
                runOnUiThread { status.text = "Estado: error de lectura"; results.text = "Error: ${e.message}" }
            }
        }
    }

    @Synchronized private fun command(cmd: String): String {
        val out = output ?: throw IllegalStateException("Sin conexión")
        val inp = input ?: throw IllegalStateException("Sin conexión")
        out.write((cmd + "\r").toByteArray())
        out.flush()
        val buffer = StringBuilder()
        val deadline = System.currentTimeMillis() + 4500
        while (System.currentTimeMillis() < deadline) {
            while (inp.available() > 0) {
                val c = inp.read().toChar()
                if (c == '>') return buffer.toString().replace("\r", " ").replace("\n", " ").trim()
                buffer.append(c)
            }
            Thread.sleep(25)
        }
        return buffer.toString().replace("\r", " ").replace("\n", " ").trim()
    }

    private fun decodeDtc(raw: String): List<String> {
        val clean = raw.uppercase().replace(Regex("[^0-9A-F]"), "")
        val marker = clean.indexOf("43")
        if (marker < 0 || marker + 2 >= clean.length) return emptyList()
        val payload = clean.substring(marker + 2)
        val out = mutableListOf<String>()
        var i = 0
        while (i + 4 <= payload.length) {
            val a = payload.substring(i, i + 2).toIntOrNull(16) ?: break
            val b = payload.substring(i + 2, i + 4).toIntOrNull(16) ?: break
            i += 4
            if (a == 0 && b == 0) continue
            val prefix = when ((a shr 6) and 3) { 0 -> "P"; 1 -> "C"; 2 -> "B"; else -> "U" }
            val digit = ((a shr 4) and 3).toString()
            val hex = "%02X%02X".format(a and 15, b)
            out.add(prefix + digit + hex)
        }
        return out.distinct()
    }

    private fun description(code: String): String = when (code) {
        "P0100" -> "Circuito del caudalímetro: revisar sensor, cableado y admisión."
        "P0101" -> "Rendimiento/rango del caudalímetro: comprobar fugas y lectura MAF."
        "P0115" -> "Circuito de temperatura de refrigerante."
        "P0120" -> "Circuito del sensor de posición de mariposa/pedal."
        "P0171" -> "Mezcla demasiado pobre (banco 1)."
        "P0172" -> "Mezcla demasiado rica (banco 1)."
        "P0201" -> "Circuito del inyector 1."
        "P0300" -> "Fallos de combustión aleatorios o múltiples."
        "P0301" -> "Fallos de combustión en cilindro 1."
        "P0302" -> "Fallos de combustión en cilindro 2."
        "P0303" -> "Fallos de combustión en cilindro 3."
        "P0304" -> "Fallos de combustión en cilindro 4."
        "P0401" -> "Caudal insuficiente del sistema EGR."
        "P0402" -> "Caudal excesivo del sistema EGR."
        "P0420" -> "Eficiencia del catalizador por debajo del umbral."
        "P0500" -> "Señal del sensor de velocidad del vehículo."
        "P2002" -> "Eficiencia del filtro de partículas por debajo del umbral."
        else -> "Código OBD2. Se necesita consultar la definición específica del fabricante y comprobar datos en vivo."
    }

    private fun show(message: String) { results.text = message }
    override fun onDestroy() {
        try { socket?.close() } catch (_: Exception) {}
        super.onDestroy()
    }
}
