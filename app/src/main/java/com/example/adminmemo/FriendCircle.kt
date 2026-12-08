package com.example.adminmemo

import android.content.Context
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.ListenerRegistration
import com.google.firebase.firestore.SetOptions
import kotlin.random.Random

data class FriendStat(
    val uid: String,
    val name: String,
    val streak: Int,
    val achieve: Int,
    val stable: Int,
    val fresh: Int,
    /** 트로피를 아직 올리지 않은 친구는 -1. */
    val trophies: Int = -1,
    /** 사례 기준 수치. 아직 올리지 않은 친구는 -1. */
    val caseStable: Int = -1,
    val caseFresh: Int = -1
)

data class FriendRequest(
    val fromUid: String,
    val name: String
)

/** 서로 수락한 친구만, 최대 3명. 디데이 타일의 숫자만 공유한다. */
object FriendCircle {
    const val MAX = 3

    private const val PREFS = "friend_circle"
    private const val ALPHABET = "23456789ABCDEFGHJKLMNPQRSTUVWXYZ"

    private val auth get() = FirebaseAuth.getInstance()
    private val db get() = FirebaseFirestore.getInstance()

    var code: String = ""
        private set
    var incoming: List<FriendRequest> = emptyList()
        private set
    var friends: List<FriendStat> = emptyList()
        private set

    private val listeners = mutableListOf<() -> Unit>()
    private var startedUid: String? = null
    private var selfReg: ListenerRegistration? = null
    private var inReg: ListenerRegistration? = null
    private var outReg: ListenerRegistration? = null
    private val friendRegs = mutableMapOf<String, ListenerRegistration>()
    private val friendStats = linkedMapOf<String, FriendStat>()
    private var lastPayload = ""

    fun addListener(listener: () -> Unit) {
        if (listener !in listeners) listeners.add(listener)
        ensureStarted()
        listener()
    }

    fun removeListener(listener: () -> Unit) {
        listeners.remove(listener)
        if (listeners.isEmpty()) stop()
    }

    fun savedName(context: Context): String {
        val saved = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString("name", "")
            .orEmpty()
            .trim()
        if (saved.isNotBlank()) return saved.take(8)
        val user = auth.currentUser
        val fromAccount = user?.displayName?.trim().orEmpty().ifBlank {
            user?.email?.substringBefore("@").orEmpty()
        }
        return fromAccount.ifBlank { "나" }.take(8)
    }

    fun displayName(context: Context, friend: FriendStat): String {
        val nick = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString("nick_${friend.uid}", "")
            .orEmpty()
            .trim()
        return nick.ifBlank { friend.name }.take(8)
    }

    fun saveFriendName(context: Context, uid: String, raw: String) {
        val name = raw.trim().take(8)
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
        if (name.isBlank()) prefs.remove("nick_$uid") else prefs.putString("nick_$uid", name)
        prefs.apply()
        notifyListeners()
    }

    fun saveName(context: Context, raw: String) {
        val name = raw.trim().take(8).ifBlank { return }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString("name", name)
            .apply()
        lastPayload = ""
        publish(context)
    }

    fun publish(context: Context) {
        val uid = auth.currentUser?.uid ?: return
        val name = savedName(context)
        val streak = StudyWeekStore.studyStreak(context)
        val mastery = StudyProgressStore.mastery(context)
        val fresh = StudyWeekStore.last7NewCount(context)
        val trophies = TrophyStore.count(context)
        val case = PhaseStore.caseSnap(context)
        val caseFresh = PhaseStore.caseFresh7(context)
        val payload = "$name|$streak|${mastery.fillPct}|${mastery.stablePct}|$fresh|$trophies" +
            "|${case.stablePct}|$caseFresh"
        if (payload == lastPayload) return
        lastPayload = payload
        val ref = db.collection("shareStats").document(uid)
        ref.get().addOnSuccessListener { snap ->
            val data = hashMapOf<String, Any>(
                "name" to name,
                "streak" to streak,
                "achieve" to mastery.fillPct,
                "stable" to mastery.stablePct,
                "fresh" to fresh,
                "trophies" to trophies,
                "caseStable" to case.stablePct,
                "caseFresh" to caseFresh,
                "updatedAt" to System.currentTimeMillis(),
                "code" to (snap.getString("code") ?: code)
            )
            if (!snap.exists()) data["friendUids"] = emptyList<String>()
            ref.set(data, SetOptions.merge())
        }.addOnFailureListener { lastPayload = "" }
    }

    fun ensureCode(onReady: (String) -> Unit, onError: (String) -> Unit) {
        val uid = auth.currentUser?.uid ?: run {
            onError("로그인 후 친구를 추가할 수 있습니다")
            return
        }
        val ref = db.collection("shareStats").document(uid)
        ref.get().addOnSuccessListener { snap ->
            val existing = snap.getString("code").orEmpty()
            if (existing.isNotBlank()) {
                code = existing
                db.collection("friendCodes").document(existing).set(mapOf("uid" to uid))
                onReady(existing)
                return@addOnSuccessListener
            }
            claimCode(uid, 0, onReady, onError)
        }.addOnFailureListener {
            onError("코드를 만들지 못했습니다")
        }
    }

    fun requestByCode(context: Context, raw: String, onDone: (String) -> Unit) {
        val uid = auth.currentUser?.uid ?: run {
            onDone("로그인 후 친구를 추가할 수 있습니다")
            return
        }
        val typed = raw.trim().uppercase()
        if (typed.length != 6) {
            onDone("코드 6자리를 입력하세요")
            return
        }
        db.collection("friendCodes").document(typed).get()
            .addOnSuccessListener { snap ->
                val to = snap.getString("uid").orEmpty()
                if (to.isBlank()) {
                    onDone("없는 코드입니다")
                    return@addOnSuccessListener
                }
                if (to == uid) {
                    onDone("내 코드입니다")
                    return@addOnSuccessListener
                }
                db.collection("shareStats").document(uid).get()
                    .addOnSuccessListener { mine ->
                        val have = uids(mine)
                        if (to in have) {
                            onDone("이미 친구입니다")
                            return@addOnSuccessListener
                        }
                        if (have.size >= MAX) {
                            onDone("친구는 3명까지입니다")
                            return@addOnSuccessListener
                        }
                        val req = hashMapOf(
                            "from" to uid,
                            "to" to to,
                            "fromName" to savedName(context),
                            "status" to "pending"
                        )
                        db.collection("friendRequests").document("${uid}_$to")
                            .set(req)
                            .addOnSuccessListener { onDone("요청을 보냈습니다. 상대가 수락하면 보입니다") }
                            .addOnFailureListener { onDone("요청을 보내지 못했습니다") }
                    }
            }
            .addOnFailureListener { onDone("코드를 확인하지 못했습니다") }
    }

    fun accept(fromUid: String, onDone: (String) -> Unit) {
        val uid = auth.currentUser?.uid ?: return
        val me = db.collection("shareStats").document(uid)
        val req = db.collection("friendRequests").document("${fromUid}_$uid")
        me.get().addOnSuccessListener { existing ->
            if (!existing.exists()) {
                me.set(
                    mapOf(
                        "name" to "나",
                        "code" to code,
                        "streak" to 0,
                        "achieve" to 0,
                        "stable" to 0,
                        "fresh" to 0,
                        "updatedAt" to System.currentTimeMillis(),
                        "friendUids" to emptyList<String>()
                    )
                ).addOnSuccessListener { accept(fromUid, onDone) }
                    .addOnFailureListener { onDone("수락하지 못했습니다") }
                return@addOnSuccessListener
            }
            acceptNow(me, req, fromUid, onDone)
        }.addOnFailureListener { onDone("수락하지 못했습니다") }
    }

    private fun acceptNow(
        me: com.google.firebase.firestore.DocumentReference,
        req: com.google.firebase.firestore.DocumentReference,
        fromUid: String,
        onDone: (String) -> Unit
    ) {
        db.runTransaction { tx ->
            val snap = tx.get(me)
            val cur = uids(snap)
            if (fromUid in cur) return@runTransaction "already"
            if (cur.size >= MAX) return@runTransaction "full"
            val reqSnap = tx.get(req)
            if (!reqSnap.exists() || reqSnap.getString("status") != "pending") return@runTransaction "gone"
            tx.update(me, "friendUids", cur + fromUid)
            tx.update(req, "status", "accepted")
            "ok"
        }.addOnSuccessListener { result ->
            onDone(when (result) {
                "full" -> "친구는 3명까지입니다"
                "gone" -> "요청이 없습니다"
                else -> "친구로 연결했습니다"
            })
        }.addOnFailureListener { onDone("수락하지 못했습니다") }
    }

    fun decline(fromUid: String) {
        val uid = auth.currentUser?.uid ?: return
        db.collection("friendRequests").document("${fromUid}_$uid").delete()
    }

    fun remove(otherUid: String, onDone: (String) -> Unit) {
        val uid = auth.currentUser?.uid ?: return
        val me = db.collection("shareStats").document(uid)
        db.runTransaction { tx ->
            val snap = tx.get(me)
            val next = uids(snap).filter { it != otherUid }
            if (snap.exists()) tx.update(me, "friendUids", next)
            val a = db.collection("friendRequests").document("${uid}_$otherUid")
            val b = db.collection("friendRequests").document("${otherUid}_$uid")
            if (tx.get(a).exists()) tx.delete(a)
            if (tx.get(b).exists()) tx.delete(b)
            null
        }.addOnSuccessListener { onDone("친구를 끊었습니다") }
            .addOnFailureListener { onDone("끊지 못했습니다") }
    }

    private fun claimCode(uid: String, attempt: Int, onReady: (String) -> Unit, onError: (String) -> Unit) {
        if (attempt > 4) {
            onError("코드를 만들지 못했습니다")
            return
        }
        val next = buildString(6) { repeat(6) { append(ALPHABET[Random.nextInt(ALPHABET.length)]) } }
        val codeRef = db.collection("friendCodes").document(next)
        codeRef.get().addOnSuccessListener { snap ->
            if (snap.exists()) {
                claimCode(uid, attempt + 1, onReady, onError)
                return@addOnSuccessListener
            }
            codeRef.set(mapOf("uid" to uid)).addOnSuccessListener {
                val stats = db.collection("shareStats").document(uid)
                stats.get().addOnSuccessListener { mine ->
                    val data = hashMapOf<String, Any>(
                        "code" to next,
                        "updatedAt" to System.currentTimeMillis()
                    )
                    if (!mine.exists()) {
                        data["name"] = "나"
                        data["streak"] = 0
                        data["achieve"] = 0
                        data["stable"] = 0
                        data["fresh"] = 0
                        data["friendUids"] = emptyList<String>()
                    }
                    stats.set(data, SetOptions.merge())
                        .addOnSuccessListener {
                            code = next
                            onReady(next)
                        }
                        .addOnFailureListener { onError("코드를 저장하지 못했습니다") }
                }
            }.addOnFailureListener { onError("코드를 만들지 못했습니다") }
        }
    }

    private fun ensureStarted() {
        val uid = auth.currentUser?.uid
        if (uid == null) {
            stop()
            code = ""
            incoming = emptyList()
            friends = emptyList()
            return
        }
        if (startedUid == uid && selfReg != null) return
        stop()
        startedUid = uid
        selfReg = db.collection("shareStats").document(uid).addSnapshotListener { snap, _ ->
            code = snap?.getString("code").orEmpty().ifBlank { code }
            val ids = uids(snap)
            syncAccepted(uid, ids)
            watchFriends(ids)
        }
        inReg = db.collection("friendRequests")
            .whereEqualTo("to", uid)
            .whereEqualTo("status", "pending")
            .addSnapshotListener { snap, _ ->
                incoming = snap?.documents?.map { doc ->
                    FriendRequest(
                        doc.getString("from").orEmpty(),
                        doc.getString("fromName").orEmpty().ifBlank { "친구" }
                    )
                }?.filter { it.fromUid.isNotBlank() }.orEmpty()
                notifyListeners()
            }
        outReg = db.collection("friendRequests")
            .whereEqualTo("from", uid)
            .whereEqualTo("status", "accepted")
            .addSnapshotListener { snap, _ ->
                val accepted = snap?.documents?.mapNotNull { it.getString("to") }.orEmpty()
                adopt(uid, accepted)
            }
    }

    private fun syncAccepted(uid: String, current: List<String>) {
        db.collection("friendRequests").whereEqualTo("to", uid).get().addOnSuccessListener { incomingDocs ->
            db.collection("friendRequests").whereEqualTo("from", uid).get().addOnSuccessListener { outgoing ->
                val live = mutableSetOf<String>()
                incomingDocs.documents.forEach { doc ->
                    if (doc.getString("status") == "accepted") doc.getString("from")?.let { live.add(it) }
                }
                outgoing.documents.forEach { doc ->
                    if (doc.getString("status") == "accepted") doc.getString("to")?.let { live.add(it) }
                }
                val next = current.filter { it in live }
                if (next.size != current.size) {
                    db.collection("shareStats").document(uid).update("friendUids", next)
                }
            }
        }
    }

    private fun adopt(uid: String, accepted: List<String>) {
        if (accepted.isEmpty()) return
        val ref = db.collection("shareStats").document(uid)
        ref.get().addOnSuccessListener { snap ->
            val cur = uids(snap)
            val next = (cur + accepted.filter { it !in cur }).distinct().take(MAX)
            if (!snap.exists() || next.size == cur.size) return@addOnSuccessListener
            ref.update("friendUids", next)
        }
    }

    private fun watchFriends(ids: List<String>) {
        val want = ids.take(MAX).toSet()
        friendRegs.keys.filter { it !in want }.forEach { id ->
            friendRegs.remove(id)?.remove()
            friendStats.remove(id)
        }
        want.forEach { id ->
            if (friendRegs.containsKey(id)) return@forEach
            friendRegs[id] = db.collection("shareStats").document(id).addSnapshotListener { snap, _ ->
                if (snap == null || !snap.exists()) {
                    friendStats.remove(id)
                } else {
                    friendStats[id] = FriendStat(
                        uid = id,
                        name = snap.getString("name").orEmpty().ifBlank { "친구" },
                        streak = (snap.getLong("streak") ?: 0L).toInt(),
                        achieve = (snap.getLong("achieve") ?: 0L).toInt(),
                        stable = (snap.getLong("stable") ?: 0L).toInt(),
                        fresh = (snap.getLong("fresh") ?: 0L).toInt(),
                        trophies = (snap.getLong("trophies") ?: -1L).toInt(),
                        caseStable = (snap.getLong("caseStable") ?: -1L).toInt(),
                        caseFresh = (snap.getLong("caseFresh") ?: -1L).toInt()
                    )
                }
                friends = want.mapNotNull { friendStats[it] }
                notifyListeners()
            }
        }
        friends = want.mapNotNull { friendStats[it] }
        notifyListeners()
    }

    private fun uids(snap: com.google.firebase.firestore.DocumentSnapshot?): List<String> {
        val raw = snap?.get("friendUids") as? List<*> ?: return emptyList()
        return raw.map { it.toString() }.filter { it.isNotBlank() }.distinct()
    }

    private fun notifyListeners() {
        listeners.toList().forEach { listener ->
            try {
                listener.invoke()
            } catch (_: Exception) {
            }
        }
    }

    private fun stop() {
        selfReg?.remove()
        inReg?.remove()
        outReg?.remove()
        friendRegs.values.forEach { it.remove() }
        selfReg = null
        inReg = null
        outReg = null
        friendRegs.clear()
        friendStats.clear()
        startedUid = null
    }
}
