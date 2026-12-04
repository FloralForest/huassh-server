-- 只新增账号表；历史 default/匿名记录不自动转移，防止首个游客认领旧数据。
CREATE TABLE IF NOT EXISTS app_user (
  id varchar(32) NOT NULL,
  username varchar(64) NOT NULL,
  password_hash varchar(255) DEFAULT NULL,
  role varchar(16) NOT NULL,
  enabled boolean NOT NULL DEFAULT true,
  created_at timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (id),
  UNIQUE KEY uk_app_user_username (username)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;
