package demo;

import java.util.List;
import java.util.Set;

import dagger.Module;
import dagger.Provides;
import dagger.multibindings.ElementsIntoSet;
import dagger.multibindings.IntoSet;

@Module
public class ConflictModule {

	@Provides
	Widget widget() {
		return null;
	}

	@Provides
	Widget otherWidget() {
		return null;
	}

	@Provides @IntoSet
	String label() {
		return "x";
	}

	@Provides
	Set<String> sets() {
		return null;
	}

	@Provides @ElementsIntoSet
	List<String> badElements() {
		return null;
	}
}