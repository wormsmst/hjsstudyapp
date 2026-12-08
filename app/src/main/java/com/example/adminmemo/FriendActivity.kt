package com.example.adminmemo

import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat

class FriendActivity : BaseActivity() {

    private val onFriends = { render() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_friends)
        val signedIn = FirebaseSyncManager.isSignedIn()
        findViewById<View>(R.id.tvFriendLogin).visibility = if (signedIn) View.GONE else View.VISIBLE
        findViewById<View>(R.id.layoutFriendBody).visibility = if (signedIn) View.VISIBLE else View.GONE
        if (!signedIn) return
        findViewById<EditText>(R.id.etFriendName).setText(FriendCircle.savedName(this))
        findViewById<View>(R.id.tvFriendCode).setOnClickListener { copyCode() }
        findViewById<View>(R.id.btnFriendName).setOnClickListener {
            val name = findViewById<EditText>(R.id.etFriendName).text.toString()
            if (name.isBlank()) {
                toast("이름을 입력하세요")
                return@setOnClickListener
            }
            FriendCircle.saveName(this, name)
            toast("이름을 저장했습니다")
        }
        findViewById<View>(R.id.btnFriendRequest).setOnClickListener {
            val code = findViewById<EditText>(R.id.etFriendCode).text.toString()
            FriendCircle.requestByCode(this, code) { toast(it) }
        }
        FriendCircle.publish(this)
        FriendCircle.ensureCode(
            onReady = { render() },
            onError = { toast(it) }
        )
    }

    override fun onStart() {
        super.onStart()
        if (FirebaseSyncManager.isSignedIn()) FriendCircle.addListener(onFriends)
    }

    override fun onStop() {
        FriendCircle.removeListener(onFriends)
        super.onStop()
    }

    private fun render() {
        if (isDestroyed || !FirebaseSyncManager.isSignedIn()) return
        findViewById<TextView>(R.id.tvFriendCode).text =
            FriendCircle.code.ifBlank { "만드는 중" }
        val incoming = findViewById<LinearLayout>(R.id.layoutFriendIncoming)
        incoming.removeAllViews()
        findViewById<View>(R.id.tvFriendIncomingTitle).visibility =
            if (FriendCircle.incoming.isEmpty()) View.GONE else View.VISIBLE
        FriendCircle.incoming.forEach { req ->
            incoming.addView(requestRow(req))
        }
        val list = findViewById<LinearLayout>(R.id.layoutFriendList)
        list.removeAllViews()
        findViewById<View>(R.id.tvFriendEmpty).visibility =
            if (FriendCircle.friends.isEmpty()) View.VISIBLE else View.GONE
        FriendCircle.friends.forEach { friend ->
            list.addView(friendRow(friend))
        }
    }

    private fun requestRow(req: FriendRequest): View {
        val row = line()
        row.addView(label(req.name, 1f))
        row.addView(action("수락") {
            FriendCircle.accept(req.fromUid) { toast(it) }
        })
        row.addView(action("거절") { FriendCircle.decline(req.fromUid) })
        return row
    }

    private fun friendRow(friend: FriendStat): View {
        val shown = FriendCircle.displayName(this, friend)
        val row = line()
        row.addView(label("$shown  ·  연속 ${friend.streak}일", 1f))
        row.addView(action("이름") { renameFriend(friend) })
        row.addView(action("끊기") {
            confirmChoice("${shown}님과 친구를 끊으시겠습니까? 서로 학습정도를 확인할 수 없습니다.", "끊기") {
                FriendCircle.remove(friend.uid) { toast(it) }
            }
        })
        return row
    }

    private fun renameFriend(friend: FriendStat) {
        val input = EditText(this)
        input.setText(FriendCircle.displayName(this, friend))
        input.setSelection(input.text.length)
        input.hint = "최대 8글자"
        AlertDialog.Builder(this)
            .setTitle("친구 이름")
            .setView(input)
            .setPositiveButton("저장") { _, _ ->
                FriendCircle.saveFriendName(this, friend.uid, input.text.toString())
                toast("이름을 바꿨습니다")
            }
            .setNegativeButton("돌아가기", null)
            .show()
    }

    private fun line(): LinearLayout {
        val row = LinearLayout(this)
        row.orientation = LinearLayout.HORIZONTAL
        row.gravity = Gravity.CENTER_VERTICAL
        row.setPadding(0, dp(8), 0, dp(8))
        return row
    }

    private fun label(text: String, weight: Float): TextView {
        val tv = TextView(this)
        tv.text = text
        tv.textSize = 15f
        tv.setTextColor(ContextCompat.getColor(this, R.color.text_main))
        tv.layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, weight)
        return tv
    }

    private fun action(text: String, onClick: () -> Unit): TextView {
        val tv = TextView(this)
        tv.text = text
        tv.textSize = 15f
        tv.setTextColor(ContextCompat.getColor(this, R.color.primary))
        tv.setPadding(dp(12), dp(6), dp(4), dp(6))
        tv.setOnClickListener { onClick() }
        return tv
    }

    private fun copyCode() {
        val code = FriendCircle.code
        if (code.isBlank()) return
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("friend-code", code))
        toast("코드를 복사했습니다")
    }

    private fun toast(text: String) {
        Toast.makeText(this, text, Toast.LENGTH_SHORT).show()
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
}
