package demo;

import java.util.Set;

import javax.inject.Named;
import javax.inject.Singleton;

import dagger.Module;
import dagger.Provides;
import dagger.multibindings.ElementsIntoSet;
import dagger.multibindings.IntoSet;

@Module
public class RunnableModule {

	@Provides @Singleton
	OrgContext orgContext(@Named("orgId") Long orgId) {
		return new OrgContext(orgId);
	}

	@Provides @IntoSet
	String shout(OrgContext orgContext) {
		return "y-" + orgContext.orgId();
	}

	@Provides @ElementsIntoSet
	public static Set<Tag> tagSet() {
		return Set.of(new Tag("a"), new Tag("b"));
	}
}