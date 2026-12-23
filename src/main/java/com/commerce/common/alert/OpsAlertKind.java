package com.commerce.common.alert;

/** 운영자 알림의 종류. 종류마다 보낼 Slack 주소를 따로 정한다 */
public enum OpsAlertKind {
	MANUAL_REVIEW("manual-review"),
	REFUND_DOUBLE_CANCELED("refund-double-canceled"),
	PG_AUTH_FAILURE("pg-auth-failure"),
	RECONCILE_BACKLOG("reconcile-backlog"),
	STOCK_RESTORE_UNCONFIRMED("stock-restore-unconfirmed"),
	STOCK_RESTORE_PUBLISH_FAILURE("stock-restore-publish-failure"),
	SERVER_ERROR("server-error"),
	SCHEDULED_JOB_FAILURE("scheduled-job-failure"),
	LOGIN_STORE_FAILURE("login-store-failure");

	private final String key;

	OpsAlertKind(String key) {
		this.key = key;
	}

	/** 주소 설정의 키 */
	public String key() {
		return key;
	}
}
