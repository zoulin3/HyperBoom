package com.hyperboom.capture

import android.content.Context
import android.os.SystemClock
import java.io.File
import org.json.JSONObject

/** Bounded failure analysis independent of the user's log switches. Never saves message text,
 * descriptions, screenshots, audio, action labels, or credentials. Called on IO, only on probes. */
internal object VoiceGuardDiagnostics {
    private const val MAX_RECORDS = 80
    private const val MAX_BYTES = 64000
    private fun safeDetails(raw: String?): JSONObject? {
        if(raw==null || raw.length>5000) return null
        val input=JSONObject(raw)
        val output=JSONObject().put("visited",input.optInt("visited")).put("incomplete",input.optBoolean("incomplete"))
            .put("verifiedAdapter",input.optBoolean("verifiedAdapter"))
        val facts=org.json.JSONArray()
        val incoming=input.optJSONArray("targetFacts")
        for(i in 0 until minOf(incoming?.length() ?: 0,12)) {
            val item=incoming?.optJSONObject(i) ?: continue
            val safe=JSONObject().put("class",item.optString("class").take(120)).put("actionCount",item.optInt("actionCount"))
            for(key in listOf("visible","enabled","clickable","longClickable","verifiedVoiceId","voiceLabel")) safe.put(key,item.optBoolean(key))
            facts.put(safe)
        }
        return output.put("targetFacts",facts)
    }

    @Synchronized fun record(context: Context,generation: Long,stage: String,reason: String?,
        checked: Boolean,elapsedMs: Long,details: String?) {
        runCatching {
            val safe = safeDetails(details)
            val entry=JSONObject().put("elapsedRealtime",SystemClock.elapsedRealtime()).put("generation",generation)
                .put("stage",stage).put("reason",reason ?: "hit").put("checked",checked).put("probeMs",elapsedMs)
            if(safe!=null) entry.put("nodeFacts",safe)
            val file=File(context.filesDir,"diagnostics/voice-guard.jsonl")
            file.parentFile?.mkdirs()
            val previous=if(file.isFile && file.length()<=MAX_BYTES) file.readLines().takeLast(MAX_RECORDS-1) else emptyList()
            val content=(previous+entry.toString()).joinToString("\n",postfix="\n")
            if(content.toByteArray().size<=MAX_BYTES) file.writeText(content) else file.writeText(entry.toString()+"\n")
        }
    }
}
