package com.example.testkotlin

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.hardware.usb.UsbManager
import android.os.Bundle
import android.util.Base64
import android.util.Log
import android.view.View
import android.widget.EditText
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import com.felhr.usbserial.UsbSerialDevice
import com.felhr.usbserial.UsbSerialInterface
import java.io.PrintWriter
import java.net.ServerSocket
import java.net.Socket
import java.util.Arrays
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

interface IUsbCallback {
    fun onConnectionEstablished()
    fun onDeviceDisconnected()
    fun onDataReceived(data: ByteArray?, num: Int)
}

class SerialEngine(private val mContext: Context, private val mCallback: IUsbCallback) {
    private val componentName = "SerialEngine"
    private val mUsbManager: UsbManager =
        mContext.getSystemService(Context.USB_SERVICE) as UsbManager

    @Volatile
    var isConnected = false
        private set

    private var serialDevice: UsbSerialDevice? = null

    fun disconnect() {
        isConnected = false
        serialDevice?.close()
        serialDevice = null
    }

    fun write(data: ByteArray?) {
        serialDevice?.write(data)
        Log.d(componentName, "Data written: " + Arrays.toString(data))
    }

    fun maybeConnect() {
        if (isConnected) {
            Log.d(componentName, "Already connected!")
            return
        }
        val deviceList = mUsbManager.deviceList
        if (deviceList.isEmpty()) {
            Log.d(componentName, "No devices found.")
            return
        }
        val device = deviceList.entries.iterator().next().value
        if (!mUsbManager.hasPermission(device)) {
            Log.d(componentName, "Permission missing, requesting...")
            val pi = PendingIntent.getBroadcast(
                mContext, 0,
                Intent("com.example.usblink.USB_PERMISSION"),
                PendingIntent.FLAG_IMMUTABLE
            )
            mUsbManager.requestPermission(device, pi)
            return
        }
        val connection = mUsbManager.openDevice(device) ?: run {
            Log.e(componentName, "Unable to open device!")
            return
        }
        serialDevice = UsbSerialDevice.createUsbSerialDevice(device, connection)?.also { dev ->
            dev.open()
            dev.setBaudRate(9600)
            dev.setDataBits(UsbSerialInterface.DATA_BITS_8)
            dev.setStopBits(UsbSerialInterface.STOP_BITS_1)
            dev.setParity(UsbSerialInterface.PARITY_NONE)
            dev.setFlowControl(UsbSerialInterface.FLOW_CONTROL_OFF)
            dev.read { data ->
                if (data != null && data.isNotEmpty()) {
                    mCallback.onDataReceived(data, data.size)
                }
            }
            isConnected = true
            mCallback.onConnectionEstablished()
        }
    }
}

class UsbEngine(private val context: Context, private val callback: IUsbCallback) {
    private val componentName = "UsbEngine"
    private val serialEngine = SerialEngine(context, callback)

    init {
        context.registerReceiver(object : BroadcastReceiver() {
            override fun onReceive(c: Context, intent: Intent) {
                if (intent.action == UsbManager.ACTION_USB_DEVICE_DETACHED) {
                    Log.d(componentName, "Device detached.")
                    serialEngine.disconnect()
                    callback.onDeviceDisconnected()
                }
            }
        }, IntentFilter(UsbManager.ACTION_USB_DEVICE_DETACHED))

        context.registerReceiver(object : BroadcastReceiver() {
            override fun onReceive(c: Context, intent: Intent) {
                if (intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)) {
                    serialEngine.maybeConnect()
                } else {
                    Toast.makeText(c, "Permission denied!", Toast.LENGTH_SHORT).show()
                }
            }
        }, IntentFilter("com.example.usblink.USB_PERMISSION"))
    }

    fun onNewIntent(intent: Intent?) = serialEngine.maybeConnect()

    val isConnected: Boolean get() = serialEngine.isConnected

    fun write(data: ByteArray) {
        if (serialEngine.isConnected) serialEngine.write(data)
        else Log.d(componentName, "Unable to write: not connected!")
    }

    fun connectionStatus(): String =
        if (serialEngine.isConnected) "Connected to Serial" else "Disconnected"
}

class MainActivity : AppCompatActivity() {

    companion object {
        const val PORT = 8765
        const val TAG = "UsbLink"

        const val MOCK_ECHO_MODE = true
    }

    private lateinit var usbEngine: UsbEngine
    private var client: Socket? = null
    private var writer: PrintWriter? = null

    private val outQueue = LinkedBlockingQueue<String>()
    private val ioLock = Any()

    private val pickImage = registerForActivityResult(
        ActivityResultContracts.GetContent()
    ) { uri ->
        if (uri == null) return@registerForActivityResult
        try {
            val bytes = contentResolver.openInputStream(uri)?.use { it.readBytes() }
            if (bytes == null || bytes.isEmpty()) {
                Toast.makeText(this, "Пустой файл", Toast.LENGTH_SHORT).show()
                return@registerForActivityResult
            }
            val b64 = Base64.encodeToString(bytes, Base64.NO_WRAP)
            Log.d(TAG, "Фото: ${bytes.size} байт, base64 ${b64.length} символов")
            enqueue("I " + b64)
            Toast.makeText(this, "Фото отправляется (${bytes.size / 1024} КБ)", Toast.LENGTH_SHORT).show()
        } catch (e: Exception) {
            Toast.makeText(this, "Не удалось прочитать фото: ${e.message}", Toast.LENGTH_SHORT).show()
        }
    }

    private val callback = object : IUsbCallback {
        override fun onConnectionEstablished() {
            runOnUiThread { updateStatus() }
            enqueue("S " + usbEngine.connectionStatus())
        }

        override fun onDeviceDisconnected() {
            runOnUiThread { updateStatus() }
            enqueue("S " + usbEngine.connectionStatus())
        }

        override fun onDataReceived(data: ByteArray?, num: Int) {
            if (data == null || num <= 0) return
            val text = String(data, 0, num, Charsets.UTF_8).trim()
            if (text.isNotEmpty()) {
                Log.d(TAG, "From USB: $text")
                enqueue("D $text")
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        usbEngine = UsbEngine(applicationContext, callback)

        findViewById<View>(R.id.button0).setOnClickListener {
            usbEngine.write("0".toByteArray())
            if (MOCK_ECHO_MODE && !usbEngine.isConnected) {
                showFromPc("-> 0")
                enqueue("D echo: 0")
            }
        }
        findViewById<View>(R.id.button1).setOnClickListener {
            usbEngine.write("1".toByteArray())
            if (MOCK_ECHO_MODE && !usbEngine.isConnected) {
                showFromPc("-> 1")
                enqueue("D echo: 1")
            }
        }

        val editTextPhone = findViewById<EditText>(R.id.editTextPhone)
        findViewById<View>(R.id.buttonSend).setOnClickListener {
            val text = editTextPhone.text.toString().trim()
            if (text.isEmpty()) {
                Toast.makeText(this, "Пусто — нечего отправлять", Toast.LENGTH_SHORT).show()
            } else if (writer == null) {
                Toast.makeText(this, "ПК не подключён — запусти usblink.py", Toast.LENGTH_LONG).show()
            } else {
                Log.d(TAG, "С телефона на ПК: $text")
                enqueue("D phone: $text")
                editTextPhone.text.clear()
            }
        }

        findViewById<View>(R.id.buttonPhoto).setOnClickListener {
            if (writer == null) {
                Toast.makeText(this, "ПК не подключён — запусти usblink.py", Toast.LENGTH_LONG).show()
            } else {
                pickImage.launch("image/*")
            }
        }

        startSenderThread()
        startBridgeServer()
        updateStatus()
        usbEngine.onNewIntent(intent)
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        usbEngine.onNewIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        usbEngine.onNewIntent(intent)
        updateStatus()
    }

    private fun enqueue(line: String) {
        if (writer != null) outQueue.offer(line)
    }

    private fun startSenderThread() {
        Thread {
            while (true) {
                val line = outQueue.poll(1, TimeUnit.SECONDS) ?: continue
                val w = synchronized(ioLock) { writer } ?: continue
                w.println(line)
                if (w.checkError()) {
                    Log.d(TAG, "sender: сокет мёртв, сбрасываю")
                    dropClient()
                }
            }
        }.start()
    }

    private fun updateStatus() {
        val tv = findViewById<TextView>(R.id.textView)
        val pcState = if (writer != null) " | ПК: да" else " | ПК: нет"
        tv.text = usbEngine.connectionStatus() + pcState
        tv.setTextColor(if (writer != null) Color.GREEN else Color.RED)
    }

    private fun showFromPc(text: String) {
        runOnUiThread {
            val tv = findViewById<TextView>(R.id.textView2)
            tv.text = if (text.length > 10) text.substring(0, 10) + "..." else text
        }
    }

    private fun showPhoto(bytes: ByteArray) {
        try {
            val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
            if (bmp == null) {
                Log.d(TAG, "Фото не декодировалось")
                return
            }
            runOnUiThread {
                findViewById<ImageView>(R.id.imageView).setImageBitmap(bmp)
                Toast.makeText(this, "Фото с ПК (${bytes.size / 1024} КБ)", Toast.LENGTH_SHORT).show()
            }
        } catch (e: Exception) {
            Log.d(TAG, "Ошибка декодирования фото: ${e.message}")
        }
    }

    private fun dropClient() {
        synchronized(ioLock) {
            try { client?.close() } catch (_: Exception) {}
            client = null
            writer = null
        }
        outQueue.clear() 
        runOnUiThread { updateStatus() }
    }

    private fun startBridgeServer() {
        Thread {
            try {
                ServerSocket(PORT).use { server ->
                    while (true) {
                        val socket = server.accept()
                        synchronized(ioLock) {
                            client?.closeQuietly()
                            client = socket
                            writer = PrintWriter(socket.getOutputStream(), true)
                        }
                        Log.d(TAG, "PC connected")
                        runOnUiThread { updateStatus() }
                        enqueue("S " + usbEngine.connectionStatus())
                        try {
                            socket.getInputStream().bufferedReader().forEachLine { line ->
                                when {
                                    line.startsWith("W ") -> {
                                        val payload = line.removePrefix("W ")
                                        showFromPc(payload)
                                        if (MOCK_ECHO_MODE && !usbEngine.isConnected) {
                                            enqueue("D echo: $payload")
                                        } else {
                                            usbEngine.write(payload.toByteArray(Charsets.UTF_8))
                                        }
                                    }
                                    line.startsWith("P ") -> {
                                        val b64 = line.removePrefix("P ")
                                        try {
                                            showPhoto(Base64.decode(b64, Base64.DEFAULT))
                                        } catch (e: Exception) {
                                            Log.d(TAG, "Плохое фото с ПК: ${e.message}")
                                        }
                                    }
                                }
                            }
                        } catch (_: Exception) {
                        }
                        Log.d(TAG, "PC disconnected")
                        dropClient()
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "Bridge server died", e)
            }
        }.start()
    }
}

private fun Socket.closeQuietly() {
    try { close() } catch (_: Exception) {}
}
