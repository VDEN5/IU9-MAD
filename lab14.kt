package com.example.testkotlin

import android.os.Bundle
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.database.FirebaseDatabase
import com.google.firebase.database.ServerValue
import org.json.JSONArray
import java.io.BufferedReader
import java.net.HttpURLConnection
import java.net.URL

class MainActivity : AppCompatActivity() {

    private val db = FirebaseDatabase.getInstance().reference
    private val auth = FirebaseAuth.getInstance()
    private var dataLoaded = false

    private lateinit var emailEdit: EditText
    private lateinit var passwordEdit: EditText
    private lateinit var dataView: TextView
    private lateinit var loginBtn: Button
    private lateinit var logoutBtn: Button

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        emailEdit = findViewById(R.id.emailEdit)
        passwordEdit = findViewById(R.id.passwordEdit)
        dataView = findViewById(R.id.dataView)
        loginBtn = findViewById(R.id.loginBtn)
        logoutBtn = findViewById(R.id.logoutBtn)

        loginBtn.setOnClickListener {
            val email = emailEdit.text.toString().trim()
            val password = passwordEdit.text.toString()

            if (email.isEmpty() || password.isEmpty()) {
                Toast.makeText(this, "Введите email и пароль", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }

            // счётчик инкрементируем ровно один раз за клик
            db.child("counter").setValue(ServerValue.increment(1))

            signIn(it, email, password)
        }

        logoutBtn.setOnClickListener {
            auth.signOut()
            Toast.makeText(this, "Вы вышли из аккаунта", Toast.LENGTH_SHORT).show()
        }
    }

    private fun signIn(view: View, email: String, password: String) {
        auth.signInWithEmailAndPassword(email, password)
            .addOnCompleteListener { task ->
                if (task.isSuccessful) {
                    Toast.makeText(view.context, "done!", Toast.LENGTH_SHORT).show()
                    loadData()
                } else {
                    val reason = task.exception?.localizedMessage ?: "неверные данные"
                    Toast.makeText(view.context, "failed :-( $reason", Toast.LENGTH_LONG).show()
                }
            }
    }

    private fun loadData() {
        if (dataLoaded) return
        dataLoaded = true

        Thread {
            try {
                val url = URL("https://mysafeinfo.com/api/data?list=mimetypes&format=json")
                val conn = url.openConnection() as HttpURLConnection
                conn.requestMethod = "GET"
                conn.connectTimeout = 10000
                conn.readTimeout = 10000

                val text = conn.inputStream.bufferedReader().use(BufferedReader::readText)
                conn.disconnect()

                val array = JSONArray(text)
                val sb = StringBuilder()

                for (i in 0 until array.length()) {
                    val obj = array.getJSONObject(i)
                    val map = HashMap<String, String>()
                    val keys = obj.keys()
                    while (keys.hasNext()) {
                        val key = keys.next()
                        map[key.lowercase()] = obj.optString(key)
                    }
                    val mime = map["mimetype"] ?: "-"
                    val type = map["type"] ?: ""
                    val description = map["description"] ?: ""

                    sb.append(mime)
                    if (type.isNotEmpty()) sb.append("  (").append(type).append(")")
                    if (description.isNotEmpty()) sb.append(" — ").append(description)
                    sb.append("\n")
                }

                runOnUiThread { dataView.text = sb.toString() }
            } catch (e: Exception) {
                dataLoaded = false
                runOnUiThread { dataView.text = "Ошибка загрузки: ${e.message}" }
            }
        }.start()
    }
}
