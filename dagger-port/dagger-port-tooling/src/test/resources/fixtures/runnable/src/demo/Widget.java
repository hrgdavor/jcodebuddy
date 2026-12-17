package demo;

import dagger.Lazy;

import javax.inject.Inject;
import javax.inject.Singleton;

@Singleton
public class Widget {

	private final OrgContext orgContext;

	private final Lazy<NamedThing> lazyNamedThing;

	@Inject
	public Widget(OrgContext orgContext, Lazy<NamedThing> lazyNamedThing) {
		this.orgContext = orgContext;
		this.lazyNamedThing = lazyNamedThing;
	}

	public OrgContext orgContext() {
		return orgContext;
	}

	public String namedThingName() {
		return lazyNamedThing.get().name();
	}
}