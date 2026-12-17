package demo;

import java.util.Set;

import dagger.Lazy;
import dagger.Module;
import dagger.Provides;
import dagger.multibindings.ElementsIntoSet;

import javax.inject.Singleton;

@Module
public class CycMbModule {

	// handlerA() is the first accessor: HandlerA's expression references provideTag,
	// whose expression references HandlerA back while it is still initializing — the
	// DelegateFactory placeholder lands at that back edge, provideTag gets its own
	// placeholder from HandlerB's expression, and both real providers are installed
	// with setDelegate as the subtree unwinds. Nothing is .get() during
	// initialization, so the tagContrib multibinding may capture the placeholders.
	@Provides @Singleton
	Tag provideTag(HandlerA handlerA, HandlerB handlerB, Set<String> tags) {
		return null;
	}

	@Provides @ElementsIntoSet
	public static Set<String> tagContrib(HandlerA handlerA, HandlerB handlerB) {
		return Set.of("a", "b");
	}
}