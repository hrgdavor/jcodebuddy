package demo;

import java.util.Set;

import dagger.Lazy;
import dagger.Module;
import dagger.Provides;
import dagger.multibindings.ElementsIntoSet;
import dagger.multibindings.IntoSet;

import javax.inject.Singleton;

@Module
public class AppModule {

	@Provides @Singleton
	Widget provideWidget(Dep dep) {
		return new Widget(dep);
	}

	@Provides
	Dep provideDep() {
		return new Dep();
	}

	@Provides @Singleton
	WidgetService provideWidgetService(Lazy<Widget> widget) {
		return null;
	}

	@Provides @Singleton
	Upcast upcast(Dep dep) {
		return null;
	}

	@Provides @ElementsIntoSet
	public static Set<String> nameContrib() {
		return Set.of("a", "b");
	}

	@Provides @IntoSet
	public static String appName() {
		return "app";
	}
}