package com.openminis.app.sandbox.offload

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import com.openminis.app.offload.OffloadPermissionManager
import com.openminis.app.sandbox.NativeOffloadHandler
import com.openminis.app.sandbox.NativeOffloadRequest
import com.openminis.app.sandbox.NativeOffloadResult
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * android-sensors — direct access to the phone's sensors, no intermediaries.
 *
 * Usage:
 *   android-sensors list [--all]                 available sensors (non-wake-up by default)
 *   android-sensors read <type> [--samples N]    one sensor, N samples (default 1)
 *   android-sensors snapshot [--types a,b,c]     several sensors at once
 *
 * <type> is a sensor type constant (accelerometer, gyroscope, light, proximity,
 * pressure, magnetometer, rotation_vector, step_counter, …) or part of a sensor name.
 */
class SensorsOffloadHandler(private val context: Context) : NativeOffloadHandler {

    private val manager: SensorManager?
        get() = context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager

    override fun handle(request: NativeOffloadRequest): NativeOffloadResult {
        val args = OffloadArgs(request.argv.drop(1), booleanFlags = setOf("all"))
        if (args.hasFlag("h", "help")) return NativeOffloadResult(0, HELP)

        val sm = manager ?: return error("no_sensor_service", "device exposes no SensorManager")
        val sub = args.positional.firstOrNull() ?: "snapshot"

        return try {
            when (sub) {
                "list" -> {
                    val all = args.hasFlag("all")
                    val arr = JSONArray()
                    sm.getSensorList(Sensor.TYPE_ALL)
                        .filter { all || !it.isWakeUpSensor }
                        .forEach {
                            arr.put(
                                JSONObject()
                                    .put("name", it.name)
                                    .put("type", typeName(it.stringType ?: it.type.toString()))
                                    .put("vendor", it.vendor)
                                    .put("power_ma", it.power)
                                    .put("resolution", it.resolution)
                                    .put("max_delay_us", it.maxDelay)
                                    .put("wakeup", it.isWakeUpSensor)
                            )
                        }
                    ok(JSONObject().put("count", arr.length()).put("sensors", arr), args)
                }

                "read" -> {
                    val want = args.positional.drop(1).joinToString(" ").trim()
                    if (want.isEmpty()) return NativeOffloadResult(2, "android-sensors: read needs a type\n$HELP")
                    val samples = (args.get("samples")?.toIntOrNull() ?: 1).coerceIn(1, 50)
                    val sensor = find(sm, want) ?: return error("not_found", "no sensor matches '$want'")
                    permissionFor(sensor)?.let { denial -> return denial }
                    val r = sample(sm, sensor, samples, timeoutMs(args))
                    ok(JSONObject().put("readings", JSONObject().put(key(sensor), r)), args)
                }

                "snapshot" -> {
                    val wanted = (args.get("types") ?: DEFAULT_TYPES)
                        .split(",").map { it.trim() }.filter { it.isNotEmpty() }
                    val readings = JSONObject()
                    val missing = JSONArray()
                    for (w in wanted) {
                        val sensor = find(sm, w)
                        if (sensor == null) { missing.put(w); continue }
                        if (permissionFor(sensor) != null) {
                            readings.put(key(sensor), JSONObject().put("error", "permission_denied"))
                            continue
                        }
                        readings.put(key(sensor), sample(sm, sensor, 1, timeoutMs(args)))
                    }
                    ok(JSONObject().put("readings", readings).put("missing", missing), args)
                }

                else -> NativeOffloadResult(2, "android-sensors: unknown subcommand '$sub'\n$HELP")
            }
        } catch (e: Throwable) {
            error("internal", e.message ?: "unknown")
        }
    }

    private fun timeoutMs(args: OffloadArgs): Long =
        (args.get("timeout")?.toLongOrNull() ?: 3000L).coerceIn(200L, 15000L)

    /** Step counter and detector need ACTIVITY_RECOGNITION on Android 10+. */
    private fun permissionFor(sensor: Sensor): NativeOffloadResult? {
        val needs = sensor.type == Sensor.TYPE_STEP_COUNTER || sensor.type == Sensor.TYPE_STEP_DETECTOR
        if (!needs) return null
        val perm = "android.permission.ACTIVITY_RECOGNITION"
        if (context.checkSelfPermission(perm) == android.content.pm.PackageManager.PERMISSION_GRANTED) return null
        val granted = runBlocking { OffloadPermissionManager.requestAndroidPermission(listOf(perm)) }
        return if (context.checkSelfPermission(perm) == android.content.pm.PackageManager.PERMISSION_GRANTED) null
        else error("permission_denied", "ACTIVITY_RECOGNITION required for step sensors (asked=$granted)")
    }

    private fun find(sm: SensorManager, want: String): Sensor? {
        val w = want.lowercase()
        val byType = TYPE_ALIASES[w]
        if (byType != null) sm.getDefaultSensor(byType)?.let { return it }
        val list = sm.getSensorList(Sensor.TYPE_ALL)
        return list.firstOrNull { it.name.lowercase().contains(w) && !it.isWakeUpSensor }
            ?: list.firstOrNull { it.name.lowercase().contains(w) }
    }

    private fun key(sensor: Sensor): String =
        TYPE_NAMES[sensor.type] ?: sensor.name.lowercase().replace(' ', '_')

    private fun typeName(s: String): String = s.removePrefix("android.sensor.")

    private fun sample(sm: SensorManager, sensor: Sensor, samples: Int, timeoutMs: Long): JSONObject {
        val latch = CountDownLatch(samples)
        val collected = mutableListOf<FloatArray>()
        var accuracy = -1
        var stamp = 0L
        val listener = object : SensorEventListener {
            override fun onSensorChanged(event: SensorEvent) {
                synchronized(collected) {
                    if (collected.size < samples) {
                        collected.add(event.values.copyOf())
                        stamp = event.timestamp
                        latch.countDown()
                    }
                }
            }
            override fun onAccuracyChanged(s: Sensor?, acc: Int) { accuracy = acc }
        }
        val ok = sm.registerListener(listener, sensor, SensorManager.SENSOR_DELAY_NORMAL)
        if (!ok) return JSONObject().put("error", "register_failed")
        val got = latch.await(timeoutMs, TimeUnit.MILLISECONDS)
        sm.unregisterListener(listener)
        if (!got && collected.isEmpty()) return JSONObject().put("error", "no_event")

        val first = collected.first()
        val out = JSONObject()
            .put("timestamp_ns", stamp)
            .put("accuracy", accuracyName(accuracy))
            .put("values", JSONArray().apply { first.forEach { put(it.toDouble()) } })
        if (first.size >= 3) {
            out.put("x", first[0]).put("y", first[1]).put("z", first[2])
            if (sensor.type == Sensor.TYPE_ACCELEROMETER) {
                var sum = 0.0
                first.forEach { sum += it * it }
                out.put("magnitude", Math.sqrt(sum))
            }
        } else if (first.isNotEmpty()) {
            out.put("value", first[0])
            if (sensor.type == Sensor.TYPE_PROXIMITY) {
                out.put("cm", first[0])
                out.put("near", first[0] < sensor.maximumRange)
            }
        }
        if (collected.size > 1) {
            out.put("samples", JSONArray().apply {
                collected.forEach { s -> put(JSONArray().apply { s.forEach { put(it.toDouble()) } }) }
            })
        }
        return out
    }

    private fun accuracyName(a: Int) = when (a) {
        SensorManager.SENSOR_STATUS_ACCURACY_HIGH -> "high"
        SensorManager.SENSOR_STATUS_ACCURACY_MEDIUM -> "medium"
        SensorManager.SENSOR_STATUS_ACCURACY_LOW -> "low"
        SensorManager.SENSOR_STATUS_UNRELIABLE -> "unreliable"
        else -> "unknown"
    }

    private fun ok(body: JSONObject, args: OffloadArgs) =
        NativeOffloadResult(0, OffloadOutput.formatBody(body.toString(2), args) + "\n")

    private fun error(code: String, message: String): NativeOffloadResult {
        val body = JSONObject().put("error", code).put("message", message)
        return NativeOffloadResult(1, body.toString() + "\n")
    }

    private companion object {
        const val DEFAULT_TYPES = "light,proximity,accelerometer"

        val TYPE_ALIASES = mapOf(
            "accelerometer" to Sensor.TYPE_ACCELEROMETER,
            "gyroscope" to Sensor.TYPE_GYROSCOPE,
            "magnetometer" to Sensor.TYPE_MAGNETIC_FIELD,
            "light" to Sensor.TYPE_LIGHT,
            "pressure" to Sensor.TYPE_PRESSURE,
            "proximity" to Sensor.TYPE_PROXIMITY,
            "gravity" to Sensor.TYPE_GRAVITY,
            "linear_acceleration" to Sensor.TYPE_LINEAR_ACCELERATION,
            "rotation_vector" to Sensor.TYPE_ROTATION_VECTOR,
            "step_counter" to Sensor.TYPE_STEP_COUNTER,
            "step_detector" to Sensor.TYPE_STEP_DETECTOR,
            "ambient_temperature" to Sensor.TYPE_AMBIENT_TEMPERATURE,
            "humidity" to Sensor.TYPE_RELATIVE_HUMIDITY,
            "heart_rate" to Sensor.TYPE_HEART_RATE,
        )

        val TYPE_NAMES = mapOf(
            Sensor.TYPE_ACCELEROMETER to "accelerometer",
            Sensor.TYPE_GYROSCOPE to "gyroscope",
            Sensor.TYPE_MAGNETIC_FIELD to "magnetometer",
            Sensor.TYPE_LIGHT to "light",
            Sensor.TYPE_PRESSURE to "pressure",
            Sensor.TYPE_PROXIMITY to "proximity",
            Sensor.TYPE_GRAVITY to "gravity",
            Sensor.TYPE_LINEAR_ACCELERATION to "linear_acceleration",
            Sensor.TYPE_ROTATION_VECTOR to "rotation_vector",
            Sensor.TYPE_STEP_COUNTER to "step_counter",
            Sensor.TYPE_STEP_DETECTOR to "step_detector",
            Sensor.TYPE_AMBIENT_TEMPERATURE to "ambient_temperature",
            Sensor.TYPE_RELATIVE_HUMIDITY to "humidity",
            Sensor.TYPE_HEART_RATE to "heart_rate",
        )

        val HELP = """
            android-sensors — direct sensor access.

            Usage:
              android-sensors list [--all]
              android-sensors read <type> [--samples N] [--timeout MS]
              android-sensors snapshot [--types light,proximity,accelerometer]

            Types: accelerometer, gyroscope, magnetometer, light, pressure, proximity,
                   gravity, linear_acceleration, rotation_vector, step_counter, …
                   or any part of a sensor's name.

            Errors: no_event (sensor silent within timeout), not_found, permission_denied.
        """.trimIndent()
    }
}
