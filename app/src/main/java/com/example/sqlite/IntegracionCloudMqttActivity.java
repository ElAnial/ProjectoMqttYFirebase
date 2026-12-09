package com.example.sqlite;

import android.os.Bundle;
import android.util.Log;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AppCompatActivity;

import com.google.firebase.firestore.FirebaseFirestore;
import com.google.firebase.firestore.QueryDocumentSnapshot;

import org.eclipse.paho.client.mqttv3.IMqttDeliveryToken;
import org.eclipse.paho.client.mqttv3.MqttCallback;
import org.eclipse.paho.client.mqttv3.MqttClient;
import org.eclipse.paho.client.mqttv3.MqttConnectOptions;
import org.eclipse.paho.client.mqttv3.MqttException;
import org.eclipse.paho.client.mqttv3.MqttMessage;
import org.eclipse.paho.client.mqttv3.persist.MemoryPersistence;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class IntegracionCloudMqttActivity extends AppCompatActivity {

    private static final String TAG = "CloudMqttBodega";
    private static final String COLECCION_FIRESTORE = "Bodega";
    private static final String BROKER_URL = "tcp://broker.hivemq.com:1883";

    // Controles Firebase
    private EditText etCodigoFirebase, etNombreFirebase, etStockFirebase, etUbicacionFirebase;
    private Button btnEnviarFirebase, btnCargarFirebase;
    private ListView lvProductosFirebase;
    private FirebaseFirestore db;

    // Controles MQTT
    private EditText etTopicMqtt, etMensajeMqtt;
    private Button btnEnviarMqtt;
    private TextView tvEstadoMqtt, tvMensajesMqtt;

    private MqttClient mqttClient;
    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final StringBuilder logMensajesMqtt = new StringBuilder();
    private String topicSuscritoActual = "";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_integracion_cloud_mqtt);

        db = FirebaseFirestore.getInstance();

        // Vincular vistas Firebase
        etCodigoFirebase = findViewById(R.id.etCodigoFirebase);
        etNombreFirebase = findViewById(R.id.etNombreFirebase);
        etStockFirebase = findViewById(R.id.etStockFirebase);
        etUbicacionFirebase = findViewById(R.id.etUbicacionFirebase);
        btnEnviarFirebase = findViewById(R.id.btnEnviarFirebase);
        btnCargarFirebase = findViewById(R.id.btnCargarFirebase);
        lvProductosFirebase = findViewById(R.id.lvProductosFirebase);

        // Vincular vistas MQTT
        etTopicMqtt = findViewById(R.id.etTopicMqtt);
        etMensajeMqtt = findViewById(R.id.etMensajeMqtt);
        btnEnviarMqtt = findViewById(R.id.btnEnviarMqtt);
        tvEstadoMqtt = findViewById(R.id.tvEstadoMqtt);
        tvMensajesMqtt = findViewById(R.id.tvMensajesMqtt);

        btnEnviarFirebase.setOnClickListener(v -> enviarProductoFirestore());
        btnCargarFirebase.setOnClickListener(v -> cargarListaFirestore());
        btnEnviarMqtt.setOnClickListener(v -> publicarMensajeMqtt());

        // Cargar lista inicial desde Firestore y conectar MQTT
        cargarListaFirestore();
        conectarYSuscribirMqtt(etTopicMqtt.getText().toString().trim());
    }

    // ==================== FIREBASE FIRESTORE ====================

    private void enviarProductoFirestore() {
        String codigo = etCodigoFirebase.getText().toString().trim();
        String nombre = etNombreFirebase.getText().toString().trim();
        String stockTexto = etStockFirebase.getText().toString().trim();
        String ubicacion = etUbicacionFirebase.getText().toString().trim();

        if (codigo.isEmpty() || nombre.isEmpty() || stockTexto.isEmpty()) {
            Toast.makeText(this, "Ingresa código, nombre y stock", Toast.LENGTH_SHORT).show();
            return;
        }

        int stock;
        try {
            stock = Integer.parseInt(stockTexto);
        } catch (NumberFormatException e) {
            Toast.makeText(this, "El stock debe ser un número entero", Toast.LENGTH_SHORT).show();
            return;
        }

        Map<String, Object> productoMap = new HashMap<>();
        productoMap.put("codigo", codigo);
        productoMap.put("nombre", nombre);
        productoMap.put("stock", stock);
        productoMap.put("ubicacion", ubicacion.isEmpty() ? "Sin asignar" : ubicacion);

        db.collection(COLECCION_FIRESTORE)
                .document(codigo)
                .set(productoMap)
                .addOnSuccessListener(unused -> {
                    Toast.makeText(this, "Enviado a Firebase correctamente", Toast.LENGTH_SHORT).show();
                    etCodigoFirebase.setText("");
                    etNombreFirebase.setText("");
                    etStockFirebase.setText("");
                    etUbicacionFirebase.setText("");
                    cargarListaFirestore();
                })
                .addOnFailureListener(e -> {
                    Log.e(TAG, "Error al enviar a Firestore", e);
                    Toast.makeText(this, "Error Firebase: " + e.getMessage(), Toast.LENGTH_SHORT).show();
                });
    }

    private void cargarListaFirestore() {
        db.collection(COLECCION_FIRESTORE)
                .get()
                .addOnCompleteListener(task -> {
                    if (task.isSuccessful() && task.getResult() != null) {
                        List<String> filas = new ArrayList<>();
                        for (QueryDocumentSnapshot doc : task.getResult()) {
                            String codigo = doc.getString("codigo");
                            String nombre = doc.getString("nombre");
                            Object stock = doc.get("stock");
                            String ubicacion = doc.getString("ubicacion");

                            String fila = (codigo != null ? codigo : doc.getId())
                                    + " | " + (nombre != null ? nombre : "")
                                    + " | Stock: " + (stock != null ? stock : 0)
                                    + " | " + (ubicacion != null ? ubicacion : "");
                            filas.add(fila);
                        }

                        ArrayAdapter<String> adapter = new ArrayAdapter<>(
                                this,
                                android.R.layout.simple_list_item_1,
                                filas
                        );
                        lvProductosFirebase.setAdapter(adapter);
                        Toast.makeText(this, "Lista cargada (" + filas.size() + ")", Toast.LENGTH_SHORT).show();
                    } else {
                        Log.e(TAG, "Error al cargar Firestore", task.getException());
                        Toast.makeText(this, "No se pudo cargar la lista", Toast.LENGTH_SHORT).show();
                    }
                });
    }

    // ==================== MQTT (ECLIPSE PAHO) ====================

    private void conectarYSuscribirMqtt(String topic) {
        String topicFinal = (topic == null || topic.isEmpty()) ? "bodega/ovalle/movimientos" : topic;

        executor.execute(() -> {
            try {
                if (mqttClient == null) {
                    String clientId = "AndroidBodega_" + MqttClient.generateClientId();
                    mqttClient = new MqttClient(BROKER_URL, clientId, new MemoryPersistence());

                    mqttClient.setCallback(new MqttCallback() {
                        @Override
                        public void connectionLost(Throwable cause) {
                            runOnUiThread(() -> tvEstadoMqtt.setText("MQTT: Conexión perdida"));
                        }

                        @Override
                        public void messageArrived(String receivedTopic, MqttMessage message) {
                            String payload = new String(message.getPayload(), StandardCharsets.UTF_8);
                            Log.d(TAG, "MQTT [" + receivedTopic + "]: " + payload);

                            runOnUiThread(() -> {
                                if (logMensajesMqtt.length() > 0) {
                                    logMensajesMqtt.append("\n");
                                }
                                logMensajesMqtt.append("[").append(receivedTopic).append("] ").append(payload);
                                tvMensajesMqtt.setText(logMensajesMqtt.toString());
                            });
                        }

                        @Override
                        public void deliveryComplete(IMqttDeliveryToken token) {
                            Log.d(TAG, "Mensaje MQTT entregado al bróker");
                        }
                    });
                }

                if (!mqttClient.isConnected()) {
                    MqttConnectOptions options = new MqttConnectOptions();
                    options.setCleanSession(true);
                    options.setAutomaticReconnect(true);
                    options.setConnectionTimeout(10);
                    mqttClient.connect(options);
                }

                if (!topicFinal.equals(topicSuscritoActual)) {
                    if (!topicSuscritoActual.isEmpty() && mqttClient.isConnected()) {
                        try {
                            mqttClient.unsubscribe(topicSuscritoActual);
                        } catch (MqttException ignored) {
                        }
                    }
                    mqttClient.subscribe(topicFinal, 0);
                    topicSuscritoActual = topicFinal;
                }

                runOnUiThread(() -> tvEstadoMqtt.setText("MQTT: Conectado | Suscrito a: " + topicFinal));
            } catch (MqttException e) {
                Log.e(TAG, "Error MQTT", e);
                runOnUiThread(() -> tvEstadoMqtt.setText("MQTT: Error al conectar (" + e.getMessage() + ")"));
            }
        });
    }

    private void publicarMensajeMqtt() {
        String topic = etTopicMqtt.getText().toString().trim();
        String mensajeTexto = etMensajeMqtt.getText().toString().trim();

        if (topic.isEmpty() || mensajeTexto.isEmpty()) {
            Toast.makeText(this, "Ingresa topic y mensaje MQTT", Toast.LENGTH_SHORT).show();
            return;
        }

        executor.execute(() -> {
            try {
                if (mqttClient == null || !mqttClient.isConnected()) {
                    conectarYSuscribirMqtt(topic);
                    Thread.sleep(600);
                }

                if (mqttClient != null && mqttClient.isConnected()) {
                    if (!topic.equals(topicSuscritoActual)) {
                        mqttClient.subscribe(topic, 0);
                        topicSuscritoActual = topic;
                    }
                    MqttMessage msg = new MqttMessage(mensajeTexto.getBytes(StandardCharsets.UTF_8));
                    msg.setQos(0);
                    mqttClient.publish(topic, msg);

                    runOnUiThread(() -> {
                        etMensajeMqtt.setText("");
                        Toast.makeText(this, "Mensaje MQTT enviado", Toast.LENGTH_SHORT).show();
                    });
                } else {
                    runOnUiThread(() ->
                            Toast.makeText(this, "Sin conexión con el bróker MQTT", Toast.LENGTH_SHORT).show());
                }
            } catch (Exception e) {
                Log.e(TAG, "Error al publicar MQTT", e);
                runOnUiThread(() ->
                        Toast.makeText(this, "Error al publicar: " + e.getMessage(), Toast.LENGTH_SHORT).show());
            }
        });
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        executor.execute(() -> {
            try {
                if (mqttClient != null) {
                    if (mqttClient.isConnected()) {
                        mqttClient.disconnect();
                    }
                    mqttClient.close();
                }
            } catch (MqttException e) {
                Log.e(TAG, "Error cerrando MQTT", e);
            }
        });
        executor.shutdown();
    }
}