package com.hrg.ucc.server.core;

public class CallManagerImpl {

	private void campaignWrapup() {
		reloadWrapupSettings(clientCall);
	}

<<<<<<< HEAD
	@Override
=======
	private void reloadWrapupSettings(PhoneCall call) {
		Long instanceId = call.getCallData().getInstanceId();
		int maxWrapupTime = infoManager.maxWrapupTime(call.getCallData().getOrgId(), instanceId);
		int auxiliaryTime = infoManager.auxiliaryTime(call.getCallData().getOrgId(), instanceId);
		call.getConversation().setMaxWrapupTime(maxWrapupTime);
		call.getConversation().setAuxiliaryTime(auxiliaryTime);
		call.getConversation().logCallStatus(call.getUuid(), "WRAPUP_SETTINGS_RELOADED",
				"instanceId", instanceId,
				"maxWrapupTime", maxWrapupTime,
				"auxiliaryTime", auxiliaryTime);
	}

>>>>>>> DEV
	public void checkMissed(PhoneCall call) {
	}
}