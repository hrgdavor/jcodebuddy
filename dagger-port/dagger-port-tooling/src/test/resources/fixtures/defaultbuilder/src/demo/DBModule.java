package demo;

import java.util.Set;

import dagger.Module;
import dagger.Provides;
import dagger.multibindings.ElementsIntoSet;
import dagger.multibindings.IntoSet;

@Module
public class DBModule {

	@Provides
	String join(Set<String> tags) {
		return null;
	}

	@Provides @ElementsIntoSet
	public static Set<String> tagSet() {
		return Set.of();
	}

	@Provides @IntoSet
	Greeting greet(Dep dep) {
		return new Greeting();
	}
}