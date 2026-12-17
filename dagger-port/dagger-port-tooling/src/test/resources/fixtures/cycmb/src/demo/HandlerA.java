package demo;

import javax.inject.Inject;
import javax.inject.Singleton;

@Singleton
public class HandlerA {

	@Inject
	public HandlerA(Tag tag) {
	}
}