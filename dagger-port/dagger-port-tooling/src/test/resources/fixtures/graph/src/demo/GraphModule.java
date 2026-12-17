package demo;

import java.util.Set;

import javax.inject.Named;
import javax.inject.Singleton;

import dagger.Lazy;
import dagger.Module;
import dagger.Provides;
import dagger.multibindings.ElementsIntoSet;
import dagger.multibindings.IntoSet;

@Module
public class GraphModule {

	@Provides @Singleton
	Widget provideWidget(Service service, Lazy<Tag> lazyTag, String join) {
		return null;
	}

	@Provides @Singleton
	String join(Set<String> labels) {
		return null;
	}

	@Provides @Singleton
	OrgContext orgContext(@Named("orgId") Long orgId) {
		return null;
	}

	@Provides @Singleton
	Tag provideTag() {
		return null;
	}

	@Provides @IntoSet
	public static String label() {
		return "x";
	}

	@Provides @ElementsIntoSet
	public static Set<Tag> tagSet() {
		return Set.of();
	}
}