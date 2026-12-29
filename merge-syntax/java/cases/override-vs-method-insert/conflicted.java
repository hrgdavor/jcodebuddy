package com.example.server.core;

public class SampleManager {

	private void campaignSummary() {
		refreshSettings(clientCall);
	}

<<<<<<< HEAD
	@Override
=======
	private void refreshSettings(CallRecord call) {
		Long instanceId = call.getData().getInstanceId();
		int maxDuration = infoManager.maxDuration(call.getData().getOrgId(), instanceId);
		int extraTime = infoManager.extraTime(call.getData().getOrgId(), instanceId);
		call.getConversation().setMaxDuration(maxDuration);
		call.getConversation().setExtraTime(extraTime);
		call.getConversation().logStatus(call.getUuid(), "SETTINGS_RELOADED",
				"instanceId", instanceId,
				"maxDuration", maxDuration,
				"extraTime", extraTime);
	}

>>>>>>> DEV
	public void checkPending(CallRecord call) {
	}
}