package demo;

import javax.inject.Inject;
import javax.inject.Named;

public class NamedThing {

	private final String name;

	@Inject
	public NamedThing(@Named("name") String name) {
		this.name = name;
	}

	public String name() {
		return name;
	}
}