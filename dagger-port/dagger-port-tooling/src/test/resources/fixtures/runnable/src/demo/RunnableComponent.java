package demo;

import java.util.Set;

import javax.inject.Named;

import dagger.BindsInstance;
import dagger.Component;

@Component(modules = RunnableModule.class)
public interface RunnableComponent {

	OrgContext orgContext();

	Widget widget();

	NamedThing namedThing();

	Set<String> labels();

	Set<Tag> tags();

	@Component.Builder
	interface Builder {

		@BindsInstance
		Builder orgId(@Named("orgId") Long orgId);

		@BindsInstance
		Builder name(@Named("name") String name);

		RunnableComponent build();
	}
}