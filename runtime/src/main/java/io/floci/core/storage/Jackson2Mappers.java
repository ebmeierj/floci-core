package io.floci.core.storage;

import tools.jackson.core.StreamReadConstraints;
import tools.jackson.core.StreamWriteConstraints;
import tools.jackson.core.json.JsonFactory;
import tools.jackson.databind.AnnotationIntrospector;
import tools.jackson.databind.BeanDescription;
import tools.jackson.databind.MapperFeature;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.annotation.JsonPOJOBuilder;
import tools.jackson.databind.cfg.MapperBuilder;
import tools.jackson.databind.cfg.MapperConfig;
import tools.jackson.databind.introspect.AccessorNamingStrategy;
import tools.jackson.databind.introspect.AnnotatedClass;
import tools.jackson.databind.introspect.DefaultAccessorNamingStrategy;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.dataformat.cbor.CBORFactory;
import tools.jackson.dataformat.cbor.CBORMapper;
import tools.jackson.dataformat.cbor.CBORReadFeature;
import tools.jackson.dataformat.cbor.CBORWriteFeature;

/**
 * The JSON and CBOR mappers the file storages start from: Jackson 3 configured to read and write what the
 * emulators' Jackson 2 storage code wrote.
 *
 * <p>Jackson 3 changed defaults that reach the bytes on disk: property names of getters whose name starts with
 * two capitals ({@code getETag()} is {@code ETag}, not {@code etag}), {@code void} getters as properties, dates as
 * ISO text rather than numbers, a nesting limit of 500 instead of 1000, failing on unknown properties, and the
 * CBOR encoding of negative big integers and of simple and undefined values. Every mapper here starts from
 * Jackson's own {@code configureForJackson2()} settings and adds the Jackson 2 behaviour those leave out:
 *
 * <ul>
 *   <li>stream factories: {@code configureForJackson2()} defaults (JSON through
 *       {@code builderWithJackson2Defaults()}), Jackson 2's read and write nesting limit of 1000, and no limit
 *       on the length of a string or a property name: every value storage writes must read back, however
 *       large (Cloud Storage keeps object bytes as base64 text in a store), and Jackson's limits of 20,000,000
 *       (Jackson 2) or 100,000,000 (Jackson 3) characters would leave a file that was written but cannot be
 *       read, which the next start would move aside as corrupt;</li>
 *   <li>CBOR: negative big integers read and written in Jackson 2's encoding, and simple and undefined values not
 *       read as embedded objects;</li>
 *   <li>mappers: {@code configureForJackson2()} (which among others fails on unknown properties, writes dates as
 *       timestamps unless a caller turns that off, and keeps declaration order rather than sorting properties),
 *       Jackson 2's property names for getters and setters, views that include unannotated properties,
 *       {@code void} methods that are not properties, and failing when map entries ordered by key have keys that
 *       cannot be compared.</li>
 * </ul>
 *
 * <p>{@link StorageJson} turns off {@code WRITE_DATES_AS_TIMESTAMPS} on top of these, and the file storages
 * turn on {@code INDENT_OUTPUT}. Together they write the bytes the emulators' storage code writes, which the
 * storage format fixtures pin.
 */
final class Jackson2Mappers {

    // No longest string or property name: storage reads back whatever it wrote. The files are written by the
    // emulator itself, so Jackson's guard against oversized input from elsewhere does not apply to them.
    private static final int UNLIMITED_LENGTH = Integer.MAX_VALUE;
    // Jackson 2's read and write nesting limit; Jackson 3 lowered both defaults to 500, and its
    // builderWithJackson2Defaults() / configureForJackson2() leave them at 500.
    private static final int JACKSON2_MAX_NESTING_DEPTH = 1000;

    private Jackson2Mappers() {
    }

    /** A JSON mapper builder with Jackson 2 defaults, including Jackson 2's nesting limit, and no length limit. */
    static JsonMapper.Builder jsonMapperBuilder() {
        JsonFactory factory = JsonFactory.builderWithJackson2Defaults()
                .streamReadConstraints(jackson2ReadConstraints())
                .streamWriteConstraints(jackson2WriteConstraints())
                .build();
        return jackson2(JsonMapper.builder(factory));
    }

    /** A CBOR mapper builder with Jackson 2 defaults, the format's own included. */
    static CBORMapper.Builder cborMapperBuilder() {
        CBORFactory factory = CBORFactory.builder()
                .configureForJackson2()
                // Jackson 3 turned these on; Jackson 2 read and wrote CBOR without them.
                .disable(CBORReadFeature.DECODE_USING_STANDARD_NEGATIVE_BIGINT_ENCODING)
                .disable(CBORReadFeature.READ_SIMPLE_VALUE_AS_EMBEDDED_OBJECT)
                .disable(CBORReadFeature.READ_UNDEFINED_AS_EMBEDDED_OBJECT)
                .disable(CBORWriteFeature.ENCODE_USING_STANDARD_NEGATIVE_BIGINT_ENCODING)
                .streamReadConstraints(jackson2ReadConstraints())
                .streamWriteConstraints(jackson2WriteConstraints())
                .build();
        return jackson2(CBORMapper.builder(factory));
    }

    /**
     * {@code configureForJackson2()} and the Jackson 2 defaults it leaves at Jackson 3's: property names from
     * accessors, views include unannotated properties, {@code void} getters are not properties, and ordering a
     * map by incomparable keys fails.
     */
    private static <M extends ObjectMapper, B extends MapperBuilder<M, B>> B jackson2(B builder) {
        return builder.configureForJackson2()
                .accessorNaming(new Jackson2AccessorNaming())
                .enable(MapperFeature.DEFAULT_VIEW_INCLUSION)
                .disable(MapperFeature.ALLOW_VOID_VALUED_PROPERTIES)
                .enable(SerializationFeature.FAIL_ON_ORDER_MAP_BY_INCOMPARABLE_KEY);
    }

    private static StreamReadConstraints jackson2ReadConstraints() {
        return StreamReadConstraints.builder()
                .maxNestingDepth(JACKSON2_MAX_NESTING_DEPTH)
                .maxStringLength(UNLIMITED_LENGTH)
                .maxNameLength(UNLIMITED_LENGTH)
                .build();
    }

    /** Jackson's write constraints limit nothing but the nesting depth, so any string is written. */
    private static StreamWriteConstraints jackson2WriteConstraints() {
        return StreamWriteConstraints.builder().maxNestingDepth(JACKSON2_MAX_NESTING_DEPTH).build();
    }

    /**
     * Jackson 2's property names for getters and setters. Jackson 3 follows the JavaBeans rule and keeps a name
     * whose first two letters are capitals as it is ({@code getETag()} is {@code ETag}); Jackson 2 lower-cased
     * the leading capitals ({@code etag}), which is the name the emulators' stored records carry.
     */
    static final class Jackson2AccessorNaming extends DefaultAccessorNamingStrategy.Provider {

        private static final long serialVersionUID = 1L;

        @Override
        public AccessorNamingStrategy forPOJO(MapperConfig<?> config, AnnotatedClass targetClass) {
            return new Naming(config, targetClass, _setterPrefix, _getterPrefix, _isGetterPrefix, _baseNameValidator);
        }

        @Override
        public AccessorNamingStrategy forBuilder(MapperConfig<?> config, AnnotatedClass builderClass,
                                                 BeanDescription valueTypeDesc) {
            // As DefaultAccessorNamingStrategy.Provider picks the builder's mutator prefix.
            AnnotationIntrospector introspector = config.getAnnotationIntrospector();
            String mutatorPrefix = valueTypeDesc == null
                    ? null : introspector.findBuilderPrefix(config, valueTypeDesc.getClassInfo());
            if (mutatorPrefix == null) {
                JsonPOJOBuilder.Value builderConfig = introspector.findPOJOBuilderConfig(config, builderClass);
                mutatorPrefix = builderConfig != null ? builderConfig.withPrefix : _withPrefix;
            }
            return new Naming(config, builderClass, mutatorPrefix, _getterPrefix, _isGetterPrefix,
                    _baseNameValidator);
        }

        @Override
        public AccessorNamingStrategy forRecord(MapperConfig<?> config, AnnotatedClass recordClass) {
            if (config.isEnabled(MapperFeature.INFER_RECORD_GETTERS_FROM_COMPONENTS_ONLY)) {
                return super.forRecord(config, recordClass);
            }
            return new DefaultAccessorNamingStrategy.RecordNaming(config, recordClass) {
                @Override
                protected String stdManglePropertyName(String basename, int offset) {
                    return jackson2Name(basename, offset, _baseNameValidator);
                }
            };
        }

        private static final class Naming extends DefaultAccessorNamingStrategy {

            Naming(MapperConfig<?> config, AnnotatedClass forClass, String mutatorPrefix, String getterPrefix,
                   String isGetterPrefix, BaseNameValidator baseNameValidator) {
                super(config, forClass, mutatorPrefix, getterPrefix, isGetterPrefix, baseNameValidator);
            }

            @Override
            protected String stdManglePropertyName(String basename, int offset) {
                return jackson2Name(basename, offset, _baseNameValidator);
            }
        }

        /** Jackson 2's {@code legacyManglePropertyName}: every leading capital is lower-cased. */
        static String jackson2Name(String basename, int offset, DefaultAccessorNamingStrategy.BaseNameValidator validator) {
            int end = basename.length();
            if (end == offset) {
                return null;
            }
            char first = basename.charAt(offset);
            if (validator != null && !validator.accept(first, basename, offset)) {
                return null;
            }
            if (first == Character.toLowerCase(first)) {
                return basename.substring(offset);
            }
            StringBuilder name = new StringBuilder(end - offset);
            for (int i = offset; i < end; i++) {
                char c = basename.charAt(i);
                char lower = Character.toLowerCase(c);
                if (c == lower) {
                    name.append(basename, i, end);
                    break;
                }
                name.append(lower);
            }
            return name.toString();
        }
    }
}
