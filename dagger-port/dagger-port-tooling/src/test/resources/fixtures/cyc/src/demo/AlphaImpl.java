package demo;

import dagger.Lazy;

import javax.inject.Inject;
import javax.inject.Singleton;

@Singleton
public class AlphaImpl implements Alpha {

	@Inject
	public AlphaImpl(Lazy<Beta> beta) {
	}
}