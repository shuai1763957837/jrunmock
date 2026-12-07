package io.jrunmock;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;

class FakeValueFactoryTest {
    @AfterEach
    void clearCache() {
        FakeValueFactory.reset();
    }

    @Test
    void buildsDistinctBeansOfTheSameClass() throws Exception {
        FakeValueFactory.reset();
        Item first = (Item) FakeValueFactory.convert(Item.class, "{\"name\":\"a\"}", getClass().getClassLoader());
        Item second = (Item) FakeValueFactory.convert(Item.class, "{\"name\":\"b\"}", getClass().getClassLoader());
        Item again = (Item) FakeValueFactory.convert(Item.class, "{\"name\":\"a\"}", getClass().getClassLoader());

        assertNotNull(first);
        assertNotNull(second);
        assertEquals("a", first.name);
        assertEquals("b", second.name);
        assertSame(first, again);
    }

    @Test
    void buildsEveryElementOfAHomogeneousList() throws Exception {
        FakeValueFactory.reset();
        Box box = (Box) FakeValueFactory.convert(Box.class,
                "{\"items\":[{\"name\":\"a\"},{\"name\":\"b\"}]}",
                getClass().getClassLoader());

        assertNotNull(box);
        assertNotNull(box.items);
        assertEquals(2, box.items.size());
        assertEquals("a", box.items.get(0).name);
        assertNotNull(box.items.get(1));
        assertEquals("b", box.items.get(1).name);
    }

    public static class Item {
        public String name;
    }

    public static class Box {
        public List<Item> items;
    }
}
