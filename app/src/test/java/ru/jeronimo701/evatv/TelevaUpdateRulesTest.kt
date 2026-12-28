package ru.jeronimo701.evatv

import java.net.URI
import org.junit.Assert.*
import org.junit.Test

class TelevaUpdateRulesTest {
    @Test fun previewAndOldTestPackageCannotUseStableUpdater(){
        assertTrue(TelevaUpdateRules.isStableInstall("ru.jeronimo701.evatv"))
        assertFalse(TelevaUpdateRules.isStableInstall("ru.jeronimo701.evatv.preview"))
        assertFalse(TelevaUpdateRules.isStableInstall("ru.jeronimo701.evatv.debug"))
        assertFalse(TelevaUpdateRules.isStableInstall("ru.jeronimo701.evatv.test15.test"))
        assertFalse(TelevaUpdateRules.isStableInstall("ru.jeronimo701.evatv.test12.test"))
        assertFalse(TelevaUpdateRules.isUpdate("ru.jeronimo701.evatv.preview","ru.jeronimo701.evatv.test15.test",66,67,setOf("same"),setOf("same")))
    }
    @Test fun previewConfigKeepsNamespaceAuthoritiesAndNoInstallerPermission(){
        val manifest=java.io.File("app/src/preview/AndroidManifest.xml").readText()
        val gradle=java.io.File("app/build.gradle.kts").readText()
        assertTrue(manifest.contains("android:debuggable=\"false\""))
        assertTrue(manifest.contains("android:allowBackup=\"false\""))
        assertFalse(manifest.contains("REQUEST_INSTALL_PACKAGES"))
        assertTrue(manifest.contains("\${applicationId}.update"))
        assertTrue(manifest.contains("android.intent.action.VIEW")&&manifest.contains("android.intent.action.SEND"))
        assertTrue(gradle.contains("ru.jeronimo701.evatv.preview")&&gradle.contains("namespace = \"ru.jeronimo701.evatv\""))
    }

    @Test fun onlyStableNewerVersionsAreOffered() {
        assertTrue(TelevaUpdateRules.newer("v0.1.31","0.1.30"))
        assertTrue(TelevaUpdateRules.newer("0.12.1","0.2.9"))
        assertFalse(TelevaUpdateRules.newer("v0.1.23","0.1.30"))
        assertFalse(TelevaUpdateRules.newer("v0.1.30","0.1.30"))
        assertFalse(TelevaUpdateRules.newer("v0.1.31-beta","0.1.30"))
    }

    @Test fun exactRepoAndReleaseAssetAreRequired() {
        val n="Televa-0.1.31.apk"
        val u="https://github.com/jeronimo701/Televa/releases/download/v0.1.31/$n"
        assertTrue(TelevaUpdateRules.assetUrl("v0.1.31",n,u))
        assertFalse(TelevaUpdateRules.assetUrl("v0.1.31",n,u.replace("/Televa/","/other/")))
        assertFalse(TelevaUpdateRules.assetUrl("v0.1.31",n,u+"?unexpected=1"))
        assertFalse(TelevaUpdateRules.assetUrl("v0.1.30",n,u))
        assertTrue(TelevaUpdateRules.allowedRedirect(URI("https://release-assets.githubusercontent.com/github-production-release-asset/x?x=1")))
        assertFalse(TelevaUpdateRules.allowedRedirect(URI("http://release-assets.githubusercontent.com/github-production-release-asset/x")))
        assertFalse(TelevaUpdateRules.allowedRedirect(URI("https://release-assets.githubusercontent.com.example.test/x")))
        assertNull(TelevaUpdateRules.checksum("foo"))
        assertEquals("a".repeat(64),TelevaUpdateRules.checksum("sha256:"+"A".repeat(64)))
    }

    @Test fun installMetadataMustMatchAndAdvance(){
        val mine=setOf("my certificate")
        assertTrue(TelevaUpdateRules.isUpdate("a","a",30,31,mine,mine))
        assertFalse(TelevaUpdateRules.isUpdate("a","b",30,31,mine,mine))
        assertFalse(TelevaUpdateRules.isUpdate("a","a",31,30,mine,mine))
        assertFalse(TelevaUpdateRules.isUpdate("a","a",31,31,mine,mine))
        assertTrue(TelevaUpdateRules.isUpdate("a","a",31,31,mine,mine,allowSame=true))
        assertFalse(TelevaUpdateRules.isUpdate("a","a",31,30,mine,mine,allowSame=true))
        assertFalse(TelevaUpdateRules.isUpdate("a","a",30,31,mine,setOf("other certificate")))
        assertFalse(TelevaUpdateRules.isUpdate("a","a",30,31,emptySet(),emptySet()))
    }
}
