# TeleStream: the TV app's cut of the library's native code. It works from outside TMessagesProj/jni, which stays as
# upstream has it, so merges from upstream never conflict here.
#
# CMake reads this file at the first project() call (CMAKE_PROJECT_INCLUDE, set in slim/library.gradle): libyuv's,
# at the top of TMessagesProj/jni/CMakeLists.txt. It defers the work to the end of that file, when every target
# exists, and then takes off the library (tmessages) the sources and the libraries of what the TV app never uses.
# Everything else is built as upstream builds it: what upstream adds is in, unless it is listed here.
#
# After a merge from upstream, the build tells when a list is out of date: a source or a library listed here that
# the library no longer has stops it (see telestream_slim_check), and code still in that needs code taken out fails
# to link.

include_guard(GLOBAL)

set(TELESTREAM_SLIM_DIR "${CMAKE_CURRENT_LIST_DIR}" CACHE INTERNAL "")

# Each group: regular expressions for the sources of tmessages (SOURCES, as written in TMessagesProj/jni/CMakeLists.txt)
# and the names of the libraries it links (LINK_LIBRARIES) that go with them.
macro(telestream_slim_groups)
    # Calls (WebRTC, tgcalls) and conference calls' end-to-end encryption (tde2e)
    set(calls_sources "(^|/)tde2e/bridge\\.cpp$")
    set(calls_libraries voipandroid tgcalls tgcalls_tp webrtc_absl openh264 tde2e tdutils)
    # HTML widgets: the client's share (the engine, libtwidget.so, is not built: slim/library.gradle)
    set(widgets_sources "TARGET_OBJECTS:twidget_client")
    set(widgets_libraries "")
    # Dictation (speech recognition, spoken language identification)
    set(dictation_sources "(^|/)tinylid_jni\\.c$" "(^|/)tinyasr_jni\\.c$")
    set(dictation_libraries "")
    # Code highlighting in messages, wallet
    set(highlight_sources "(^|/)prisma/bridge/")
    set(highlight_libraries prisma)
    set(wallet_sources "")
    set(wallet_libraries wallet_engine_jni wallet_engine_cpp)
    # Media: GIFs and videos (FFmpeg, VPX, dav1d), voice messages (Opus, rnnoise), animated and video stickers,
    # the intro animation, passport scanning. The TV plays its video in the WebView.
    set(media_sources
            "(^|/)gifvideo\\.cpp$" "(^|/)ffmpeg_jni\\.cc$" "(^|/)audio\\.c$" "(^|/)webm_encoder\\.c$"
            "(^|/)lottie\\.cpp$" "(^|/)intro/" "(^|/)secureid_ocr\\.cpp$" "(^|/)genann\\.c$" "(^|/)fast-edge\\.cpp$"
            "(^|/)third_party/xiph/")
    set(media_libraries avformat avcodec avutil swscale swresample libvpx libdav1d libopus rnnoise)

    set(TELESTREAM_SLIM_GROUPS calls widgets dictation highlight wallet media)
endmacro()

# A pattern or a library that matches nothing means upstream changed what it refers to: the list is out of date.
function(telestream_slim_check kind pattern matched)
    if(NOT matched)
        message(FATAL_ERROR "TeleStream (TMessagesProj_AppTV/slim/native.cmake): the library has no ${kind} "
                "'${pattern}' any more. Update the list after the merge from upstream.")
    endif()
endfunction()

function(telestream_slim)
    set(lib "${NATIVE_LIB}")
    if(NOT TARGET "${lib}")
        message(FATAL_ERROR "TeleStream (TMessagesProj_AppTV/slim/native.cmake): no library target "
                "'${NATIVE_LIB}' (NATIVE_LIB) in TMessagesProj/jni/CMakeLists.txt")
    endif()
    telestream_slim_groups()
    set(drop_sources "")
    set(drop_libraries "")
    foreach(group IN LISTS TELESTREAM_SLIM_GROUPS)
        list(APPEND drop_sources ${${group}_sources})
        list(APPEND drop_libraries ${${group}_libraries})
    endforeach()

    # sources
    get_target_property(sources ${lib} SOURCES)
    list(LENGTH drop_sources count)
    math(EXPR last "${count} - 1")
    set(kept "")
    foreach(source IN LISTS sources)
        set(drop FALSE)
        foreach(i RANGE ${last})
            list(GET drop_sources ${i} pattern)
            if(source MATCHES "${pattern}")
                set(drop TRUE)
                set(matched_${i} TRUE)
            endif()
        endforeach()
        if(NOT drop)
            list(APPEND kept "${source}")
        endif()
    endforeach()
    foreach(i RANGE ${last})
        list(GET drop_sources ${i} pattern)
        telestream_slim_check("source matching" "${pattern}" "${matched_${i}}")
    endforeach()
    # what jni.c's JNI_OnLoad calls in the sources taken out (weak: the real one wins when its source is in)
    list(APPEND kept "${TELESTREAM_SLIM_DIR}/stubs.c")
    set_property(TARGET ${lib} PROPERTY SOURCES "${kept}")

    # libraries; tmessages keeps their usage requirements (include paths, definitions, options, C++ standard), so
    # what is left is compiled as upstream compiles it
    foreach(property LINK_LIBRARIES INTERFACE_LINK_LIBRARIES)
        get_target_property(libraries ${lib} ${property})
        if(NOT libraries)
            continue()
        endif()
        set(kept "")
        foreach(library IN LISTS libraries)
            if(library IN_LIST drop_libraries)
                set(removed_${library} TRUE)
            else()
                list(APPEND kept "${library}")
            endif()
        endforeach()
        set_property(TARGET ${lib} PROPERTY ${property} "${kept}")
    endforeach()
    foreach(library IN LISTS drop_libraries)
        telestream_slim_check("library" "${library}" "${removed_${library}}")
        if(TARGET ${library})
            target_include_directories(${lib} PRIVATE $<TARGET_PROPERTY:${library},INTERFACE_INCLUDE_DIRECTORIES>)
            target_compile_definitions(${lib} PRIVATE $<TARGET_PROPERTY:${library},INTERFACE_COMPILE_DEFINITIONS>)
            target_compile_options(${lib} PRIVATE $<TARGET_PROPERTY:${library},INTERFACE_COMPILE_OPTIONS>)
            target_compile_features(${lib} PRIVATE $<TARGET_PROPERTY:${library},INTERFACE_COMPILE_FEATURES>)
        endif()
    endforeach()
    message(STATUS "TeleStream: ${lib} without ${TELESTREAM_SLIM_GROUPS}")
endfunction()

cmake_language(DEFER DIRECTORY "${CMAKE_SOURCE_DIR}" CALL telestream_slim)
