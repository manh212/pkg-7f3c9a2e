package com.google.android.accessibility.talkback.livescreencontrol

internal enum class ImportantAction(val key: String, val description: String) {
    PAYMENT("payment", "Thanh toán hoặc chuyển tiền"),
    MESSAGE("message", "Gửi tin nhắn hoặc thư điện tử"),
    PUBLISH("publish", "Đăng, bình luận hoặc chia sẻ nội dung"),
    ORDER("order", "Đặt hàng, đặt vé hoặc đặt xe"),
    PERMISSION("permission", "Thay đổi quyền truy cập"),
    INSTALL("install", "Cài đặt hoặc gỡ cài đặt ứng dụng"),
    DELETE("delete", "Xóa dữ liệu"),
    ACCOUNT("account", "Thay đổi tài khoản hoặc bảo mật"),
    AGREEMENT("agreement", "Đồng ý điều khoản hoặc đăng ký dịch vụ"),
    CALL("call", "Thực hiện cuộc gọi");

    companion object {
        fun fromKey(key: String?): ImportantAction? = entries.firstOrNull { it.key == key }
    }
}

internal data class ActionEvidence(
    val labels: List<String> = emptyList(),
    val resourceId: String = "",
    val packageName: String = "",
    val screen: List<String> = emptyList(),
    val draft: Boolean = false,
    val editable: Boolean = false,
    val keyboardSubmit: Boolean = false,
    val swipe: Boolean = false,
)

internal object ImportantActionPolicy {
    private fun normalize(value: String) = LiveScreenTouchDispatcher.normalizeLabel(value)
    private fun String.has(vararg phrases: String): Boolean =
        phrases.any { " $this ".contains(" $it ") }

    fun classify(evidence: ActionEvidence, suggested: ImportantAction? = null): ImportantAction? {
        if (evidence.editable && !evidence.keyboardSubmit) return null
        val labels = evidence.labels.map(::normalize).filter { it.isNotBlank() }.toSet()
        val screen = evidence.screen.map(::normalize).filterNot { it in labels }.joinToString(" ")
        val id = normalize(evidence.resourceId.substringAfterLast('/'))
        val pkg = evidence.packageName.lowercase()
        fun exact(vararg words: String) = words.any { it in labels }
        fun target(vararg words: String) = labels.any { it.has(*words) }

        if (evidence.swipe && !target("vuot de", "keo de", "swipe to", "slide to", "drag to") &&
            !id.has("slide confirm", "swipe confirm", "slider confirm") &&
            !(labels.isEmpty() && suggested != null)) return null
        if (exact("huy", "cancel", "quay lai", "back", "dong", "close", "tiep tuc", "continue", "next",
                "tiep theo", "tim kiem", "search", "chinh sua", "edit", "xem truoc", "preview",
                "them vao gio hang", "add to cart", "chon nguoi nhan", "select recipient",
                "nhap so tien", "enter amount", "khong cho phep", "don t allow", "deny")) return null
        if (labels.any { it.startsWith("mo ") || it.startsWith("open ") || it.startsWith("xem ")
                || it.startsWith("view ") || it.startsWith("quan ly ") || it.startsWith("manage ")
                || it.startsWith("chon ") || it.startsWith("select ") }) return null

        val review = screen.has("xac nhan giao dich", "xac nhan chuyen tien", "kiem tra thong tin",
            "kiem tra lai", "chi tiet giao dich", "transaction details",
            "review transfer", "review payment", "confirm transfer", "confirm payment",
            "xac nhan thanh toan", "ban co chac", "are you sure", "xac nhan don hang",
            "review order", "confirm order", "order summary", "payment summary")
        val money = screen.has("so tien", "amount", "tong tien", "total amount", "tong thanh toan", "vnd", "vnđ")
        val recipient = screen.has("nguoi nhan", "tai khoan nhan", "tai khoan thu huong", "recipient",
            "beneficiary", "nguoi thu huong", "so tai khoan", "ma giao dich", "transaction", "giao dich")
        val checkout = screen.has("dia chi giao hang", "shipping address", "phuong thuc thanh toan",
            "payment method") && screen.has("tong don hang", "order total", "tong cong", "order summary", "tong thanh toan")
        val ride = screen.has("diem don", "pickup", "diem den", "drop off", "destination") &&
            screen.has("gia cuoc", "fare", "chi phi", "price", "tong tien")
        val confirm = exact("xac nhan", "confirm", "ok", "dong y", "agree", "yes", "co", "chap nhan", "accept")
        val hasPermissionPrompt = pkg.endsWith(".permissioncontroller") || pkg.endsWith(".packageinstaller") ||
            screen.has("allow this app", "cho phep ung dung", "cho phep truy cap", "app permissions",
                "quyen cua ung dung", "permission request")
        val composer = screen.has("soan thu", "compose email", "nhap tin nhan", "type a message",
            "write a message", "message composer", "viet binh luan", "write a comment")
        val hasDraft = evidence.draft || composer
        val deletionReview = screen.has("ban co chac", "are you sure", "khong the hoan tac", "cannot be undone",
            "xac nhan xoa", "confirm deletion", "delete permanently", "xoa vinh vien")
        val accountReview = screen.has("doi mat khau", "change password", "xoa tai khoan", "delete account",
            "two factor authentication", "xac thuc hai yeu to", "security settings", "bao mat tai khoan")
        val agreementReview = screen.has("dieu khoan", "terms of service", "terms and conditions", "goi dang ky",
            "subscription", "thanh vien tra phi")

        if (evidence.keyboardSubmit) {
            if (exact("search", "tim kiem", "next", "tiep theo")) return null
            if (hasDraft && (exact("gui", "send") || suggested == ImportantAction.MESSAGE || composer && evidence.draft ||
                    id.has("send", "send button", "action send"))) return ImportantAction.MESSAGE
            if (suggested != null) return suggested
            return null
        }
        if (hasPermissionPrompt && (target("cho phep", "allow", "while using", "chi lan nay", "only this time",
                "grant", "thu hoi", "revoke", "khong cho phep") || confirm ||
                id.has("permission allow button", "permission allow foreground only button",
                    "permission allow one time button", "permission allow always button"))) return ImportantAction.PERMISSION
        if (target("xac nhan chuyen tien", "confirm transfer", "xac nhan thanh toan", "confirm payment",
                "thanh toan ngay", "pay now", "transfer now", "chuyen tien ngay") &&
            (review || money && recipient || checkout || suggested == ImportantAction.PAYMENT)) return ImportantAction.PAYMENT
        if ((exact("chuyen tien", "transfer", "thanh toan", "pay", "gui tien", "send money") || confirm) &&
            (money && recipient && (review || suggested == ImportantAction.PAYMENT) ||
                review && screen.has("chuyen tien", "transfer", "thanh toan", "payment") && money)) {
            return ImportantAction.PAYMENT
        }
        if (exact("chuyen tien", "transfer", "thanh toan", "pay", "gui tien", "send money") &&
            !review && !checkout && !(money && recipient && suggested == ImportantAction.PAYMENT)) return null

        if (target("dat hang ngay", "place order", "buy now", "mua ngay", "confirm booking",
                "xac nhan dat xe", "xac nhan dat hang", "xac nhan dat ve", "book now") &&
            (checkout || ride || review || suggested == ImportantAction.ORDER)) return ImportantAction.ORDER
        if ((exact("dat hang", "dat xe", "dat ve", "book", "order", "mua", "buy") || confirm) &&
            (checkout || ride || review && screen.has("don hang", "order", "booking", "dat ve", "dat xe"))) {
            return ImportantAction.ORDER
        }
        if (exact("dat hang", "dat xe", "dat ve", "book", "order", "mua", "buy") &&
            !checkout && !ride && !review) return null

        if (target("gui tin nhan", "send message", "gui thu", "send email") || exact("gui", "send") ||
            id.has("send", "send button", "button send", "send message", "send email", "btn send", "send btn")) {
            if (hasDraft || suggested == ImportantAction.MESSAGE && !exact("gui tin nhan", "send message"))
                return ImportantAction.MESSAGE
        }
        if (exact("gui tin nhan", "send message") && !hasDraft) return null
        if ((exact("dang", "post", "publish", "binh luan", "comment", "chia se", "share") ||
                target("dang bai", "post comment", "publish post", "share now", "chia se ngay")) &&
            (suggested == ImportantAction.PUBLISH || composer && evidence.draft &&
                !exact("chia se", "share") || evidence.draft && screen.has("tao bai viet", "create post", "viet bai", "write post"))) {
            return ImportantAction.PUBLISH
        }

        if ((target("go cai dat", "uninstall", "cai dat ung dung", "install app", "install now") ||
                exact("cai dat", "install") || confirm) &&
            (pkg.endsWith(".packageinstaller") || screen.has("do you want to install", "ban co muon cai dat",
                "do you want to uninstall", "ban co muon go cai dat", "xac nhan go cai dat") ||
                suggested == ImportantAction.INSTALL)) return ImportantAction.INSTALL
        if (exact("cai dat", "settings", "install") && suggested != ImportantAction.INSTALL) return null
        if (target("xoa vinh vien", "delete permanently", "xoa cho moi nguoi", "delete for everyone",
                "xoa tat ca", "delete all", "factory reset", "khoi phuc cai dat goc", "empty trash") &&
            (deletionReview || suggested == ImportantAction.DELETE)) return ImportantAction.DELETE
        if ((exact("xoa", "delete", "remove", "erase") || confirm) && deletionReview)
            return if (accountReview) ImportantAction.ACCOUNT else ImportantAction.DELETE

        if ((confirm || target("luu mat khau", "save password", "xac nhan doi mat khau", "change password",
                "xoa tai khoan", "delete account", "tat xac thuc", "disable two factor")) &&
            accountReview && (review || evidence.draft || suggested == ImportantAction.ACCOUNT)) return ImportantAction.ACCOUNT
        if ((confirm || exact("dang ky", "subscribe", "accept terms", "dong y dieu khoan")) && agreementReview)
            return ImportantAction.AGREEMENT
        if (exact("goi", "call", "goi ngay", "call now") && suggested == ImportantAction.CALL) return ImportantAction.CALL
        if (exact("cho phep", "allow", "grant") && (hasPermissionPrompt || suggested == ImportantAction.PERMISSION))
            return ImportantAction.PERMISSION

        return suggested
    }
}
