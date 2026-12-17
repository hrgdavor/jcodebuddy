package demo;

import javax.inject.Inject;

public class Widget {

	private final Dep dep;

	@Inject
	public Widget(Dep dep) {
		this.dep = dep;
	}
}