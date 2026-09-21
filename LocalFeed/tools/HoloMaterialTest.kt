import com.localfeed.app.core.HoloGeometry
import com.localfeed.app.core.HoloMaterial
import com.localfeed.app.core.HoloMaterialRules

fun main() {
    check(HoloMaterialRules.resolve(HoloMaterial.AUTO, 0) == HoloMaterial.AURORA)
    check(HoloMaterialRules.resolve(HoloMaterial.AUTO, 4) == HoloMaterial.AURORA)
    check(HoloMaterialRules.resolve(HoloMaterial.AUTO, 5) == HoloMaterial.GALAXY)
    check(HoloMaterialRules.resolve(HoloMaterial.GALAXY, 0) == HoloMaterial.GALAXY)
    check(HoloMaterial.AUTO.nextManual() == HoloMaterial.AURORA)
    check(HoloMaterial.AURORA.nextManual() == HoloMaterial.GALAXY)
    check(HoloMaterial.GALAXY.nextManual() == HoloMaterial.AUTO)
    val rect = HoloGeometry.content(500, 700, 7, 7, 7, 7)
    check(rect.left == 7f && rect.top == 7f && rect.right == 493f && rect.bottom == 693f)
    check(rect.width == 486f && rect.height == 686f)
    val clamped = HoloGeometry.content(5, 5, 20, 20, 20, 20)
    check(clamped.width == 0f && clamped.height == 0f)
    println("Holo material mapping and shared content geometry: PASS")
}
