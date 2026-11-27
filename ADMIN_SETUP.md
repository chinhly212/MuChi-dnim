# MuChi Admin – thiết lập quản trị

## 1. Quyền đăng nhập Admin

Ứng dụng dùng Supabase Auth. Tài khoản quản trị phải được cấp quyền ở **app_metadata** (không dùng user_metadata vì người dùng có thể tự sửa user_metadata).

Trong Supabase Dashboard → Authentication → Users:
1. Mở đúng tài khoản quản trị.
2. Chỉnh sửa App Metadata / Raw App Meta Data thành JSON có trường:
   `{"role":"admin"}`
3. Lưu lại, sau đó đăng xuất và đăng nhập lại trong MuChi Admin.

Không cấp role admin cho tài khoản người dùng thông thường. Edge Function đọc lại app_metadata từ Auth Admin API ở máy chủ cho mỗi request.

## 2. Supabase

Project đang dùng: `odxgthsecijktkkubjwf` (NiChi).
- Edge Function `admin-api`: xác thực admin, dashboard, tìm người dùng, cấp Pro, khóa/mở khóa, reset hạn mức, xử lý tickets và transactions.
- Edge Function `user-support`: nhận error report và ticket từ phiên đăng nhập người dùng.
- Bảng `error_logs`, `tickets`, `transactions`, `admin_audit_logs`.
- Các bảng quản trị bật RLS và không cấp quyền trực tiếp cho anon/authenticated; chỉ Edge Function server-side dùng service role.
- APK chỉ chứa publishable key, tuyệt đối không chứa service-role/secret key.

## 3. Build APK

GitHub Actions tự build khi push lên main:
`.github/workflows/build.yml`

Workflow dùng JDK 17, Gradle 8.9, cache Gradle, chạy `gradle --no-daemon --parallel assembleDebug` và lưu APK thành artifact `muchi-admin-debug`.

## 4. Phần tích hợp còn phụ thuộc app MuChi / cổng thanh toán

- Để log lỗi xuất hiện, app MuChi cần gọi `user-support` với action `report_error` khi gặp lỗi cần báo cáo.
- Để khiếu nại xuất hiện, app MuChi cần gọi `user-support` với action `create_ticket`.
- Lịch sử Pro thủ công được ghi tự động bởi `admin-api`. Giao dịch ZaloPay chỉ được ghi nhận khi callback/webhook ZaloPay hiện hữu được nối vào bảng `transactions`; không được cho client tự gửi trạng thái success.
- MuChi Android hiện tại cần được cập nhật để kiểm tra `status` và hiển thị `ban_reason`, cũng như áp dụng `plan/pro_expires_at/pro_permanent` và ghi nhận `daily_used` từ backend.
