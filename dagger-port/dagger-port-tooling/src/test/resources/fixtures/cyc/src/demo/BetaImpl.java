package demo;

import javax.inject.Inject;
import javax.inject.Singleton;

@Singleton
public class BetaImpl implements Beta {

	@Inject
	public BetaImpl(Alpha alpha) {
	}
}