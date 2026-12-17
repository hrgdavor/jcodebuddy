package demo;

import java.util.Set;

import javax.inject.Named;
import javax.inject.Singleton;

import dagger.BindsInstance;
import dagger.Component;

@Singleton
@Component(modules = { GraphModule.class, GraphBindModule.class })
public interface GraphComponent {

	Widget widget();

	Set<String> labels();

	Set<Tag> tags();

	Marker marker();

	OrgContext orgContext();

	ComponentAware componentAware();

	Note note();

	default String helper() {
		return "ignored";
	}

	@Component.Builder
	interface Builder {

		@BindsInstance
		Builder orgId(@Named("orgId") Long orgId);

		@BindsInstance
		Builder note(Note note);

		GraphComponent build();
	}
}