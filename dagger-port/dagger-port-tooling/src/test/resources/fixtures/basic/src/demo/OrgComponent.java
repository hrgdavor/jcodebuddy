package demo;

import dagger.BindsInstance;
import dagger.Component;

import javax.inject.Named;

@Component(modules = AppModule.class)
public interface OrgComponent {

	@Component.Builder
	interface Builder {

		@BindsInstance
		Builder orgId(@Named("orgId") Long orgId);

		@BindsInstance
		Builder mainApp(AppComponent app);

		OrgComponent build();
	}

	Widget widget();
}