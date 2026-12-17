package demo;

public class OrgContext {

	private final Long orgId;

	public OrgContext(Long orgId) {
		this.orgId = orgId;
	}

	public Long orgId() {
		return orgId;
	}
}