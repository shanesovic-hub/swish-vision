import com.houseofswish.swishvision.core.NetTexture
import java.io.DataInputStream
import java.util.Locale
// Per-frame net scores: shot, ms from call, hem (lower mesh) similarity, ring similarity, contrast.
fun main() {
    val data = DataInputStream(System.`in`.buffered())
    val frame = FloatArray(NetTexture.N)
    val nt = NetTexture()
    println("shot,dt,hem,ring,contrast")
    repeat(data.readInt()) {
        val id = data.readInt(); nt.reset()
        repeat(data.readInt()) { i ->
            val dt = data.readInt()
            for (k in frame.indices) frame[k] = data.readFloat()
            if (i < 4) nt.reference(frame) else { nt.compare(frame); println(String.format(Locale.US, "%d,%d,%.4f,%.4f,%.2f", id, dt, nt.hem, nt.ring, nt.contrast)) }
        }
    }
}
