// OpenXR for the Android version: any headset whose runtime speaks standard OpenXR with OpenGL ES.
// It mirrors desktop/Headset.kt. The Kotlin side (XrHeadset.kt) does the maths and the drawing;
// this side owns the OpenXR session, the EGL context and the eye pictures.
//
// Everything here runs on the graphics thread, the one that called create(), but for loadModel, which
// XrHeadset.kt calls from a thread of its own and waits for before destroy().

#include <jni.h>
#include <EGL/egl.h>
#include <EGL/eglext.h>
#include <GLES3/gl32.h>
#include <GLES2/gl2ext.h>
#include <android/log.h>

#define XR_USE_PLATFORM_ANDROID
#define XR_USE_GRAPHICS_API_OPENGL_ES
#include <openxr/openxr.h>
#include <openxr/openxr_platform.h>

#include "ktx.h"

#include <algorithm>
#include <atomic>
#include <cmath>
#include <cstring>
#include <memory>
#include <mutex>
#include <string>
#include <vector>

#define LOG(...) __android_log_print(ANDROID_LOG_INFO, "StormLightXr", __VA_ARGS__)

namespace {

struct Eye {
  XrSwapchain chain = XR_NULL_HANDLE;
  std::vector<GLuint> framebuffers;
  std::vector<GLuint> textures;
  GLuint depth = 0;
  // Which of its images is being drawn.
  uint32_t index = 0;
  int width = 0;
  int height = 0;
};

// A controller's model that the headset places and moves itself.
struct Model {
  XrRenderModelEXT handle = XR_NULL_HANDLE;
  XrSpace space = XR_NULL_HANDLE;
  std::vector<std::string> parts;
};

struct Hand {
  XrPath path = XR_NULL_PATH;
  XrSpace aim = XR_NULL_HANDLE;
  // Where the controller is held, which is where the headset's model of it belongs.
  XrSpace grip = XR_NULL_HANDLE;
  // A hand without a controller, for headsets that can see it.
  XrHandTrackerEXT tracker = XR_NULL_HANDLE;
  bool pinch = false;
  bool middlePinch = false;
  XrVector3f pointing{0, 0, 0};
  // Where its joints are now, and how big it is beside the headset's model of a hand.
  XrPosef joints[XR_HAND_JOINT_COUNT_EXT] = {};
  float size = 1;
  // The headset's own model of a hand, as it is when its joints are at [bind]. Empty without one.
  std::vector<XrPosef> bind;
  std::vector<XrVector3f> points, normals;
  std::vector<XrVector4sFB> jointsOf;
  std::vector<XrVector4f> weights;
  std::vector<int16_t> corners;
  int meshTries = 0;
};

// The film on a layer of its own, which the headset scales straight to its display. Drawn into the
// eyes' pictures and scaled again from there, it would lose some of its sharpness.
struct Film {
  bool cylinders = false;
  bool settings = false;
  bool refused = false;
  bool ready = false;
  int maxWidth = 0;
  int maxHeight = 0;
  XrSwapchain chain = XR_NULL_HANDLE;
  std::vector<GLuint> textures;
  std::vector<GLuint> framebuffers;
  uint32_t index = 0;
  int width = 0;
  int height = 0;
  int levels = 1;
};

struct State {
  XrInstance instance = XR_NULL_HANDLE;
  XrSystemId system = XR_NULL_SYSTEM_ID;
  XrSession session = XR_NULL_HANDLE;
  XrSpace local = XR_NULL_HANDLE;
  XrSpace head = XR_NULL_HANDLE;
  XrSessionState state = XR_SESSION_STATE_UNKNOWN;
  bool running = false;
  bool lost = false;
  bool recentred = false;
  bool passthrough = false;
  // What the headset shows behind the app when the app doesn't ask for the room.
  XrEnvironmentBlendMode blend = XR_ENVIRONMENT_BLEND_MODE_OPAQUE;
  bool multisampled = false;
  std::string name;
  std::string error;

  EGLDisplay display = EGL_NO_DISPLAY;
  EGLConfig config = nullptr;
  EGLContext context = EGL_NO_CONTEXT;
  EGLSurface surface = EGL_NO_SURFACE;

  Eye eyes[2];
  // Both eyes drawn at once, as two layers of eyes[0]'s images (multiview). [depths] is their depth.
  bool multiview = false;
  GLuint depths = 0;
  Hand hands[2];
  XrActionSet actions = XR_NULL_HANDLE;
  XrAction aim = XR_NULL_HANDLE, held = XR_NULL_HANDLE, stick = XR_NULL_HANDLE;
  // Trigger, grip, lower, upper, stick press: PadButton's order. What each does is Kotlin's to say.
  XrAction buttons[5] = {};
  // How far the trigger and the grip are squeezed, for moving them on the model where the headset leaves that to us.
  XrAction pulls[2] = {};
  // The controller layouts beyond the standard ones that this headset knows.
  bool pico = false, focus3 = false, cosmos = false, hp = false, handProfile = false;
  XrPath handPath = XR_NULL_PATH, simplePath = XR_NULL_PATH;

  bool handTracking = false;
  bool handAim = false;
  bool handMesh = false;
  bool swipes = false;
  // The thumb on the side of the index finger: left, right, forward, back, tap.
  XrAction thumbs[5] = {};
  XrVector3f headAt{0, 0, 0};
  XrTime nextTrackerTry = 0;
  PFN_xrLocateHandJointsEXT findJoints = nullptr;
  // The headset's own models of its controllers, and whether another controller may be in use now.
  bool renderModels = false;
  // And the standard way to ask for them, which other headsets may know too.
  bool standardModels = false;
  PFN_xrGetRenderModelStateEXT modelState = nullptr;
  bool controllersChanged = false;
  bool refreshRate = false;
  bool performance = false;
  Film film;

  XrTime time = 0;
  bool shouldRender = false;
  bool viewsValid = false;
  XrView views[2]{};
  jobject activity = nullptr;
};

State xr;

// Every model of the session, which end with it.
std::vector<std::unique_ptr<Model>> models;
std::mutex modelsLock;
// The one for each hand now.
std::atomic<Model*> current[2];

PFNGLFRAMEBUFFERTEXTURE2DMULTISAMPLEEXTPROC framebufferTextureMultisample = nullptr;
PFNGLRENDERBUFFERSTORAGEMULTISAMPLEEXTPROC renderbufferStorageMultisample = nullptr;
PFNGLFRAMEBUFFERTEXTUREMULTISAMPLEMULTIVIEWOVRPROC framebufferTextureMultiview = nullptr;

bool failed(XrResult result, const char* what) {
  if (XR_SUCCEEDED(result)) return false;
  char text[XR_MAX_RESULT_STRING_SIZE] = "";
  if (xr.instance != XR_NULL_HANDLE) xrResultToString(xr.instance, result, text);
  xr.error = std::string("The VR system failed to ") + what + " (" + (text[0] ? text : std::to_string(result)) + ").";
  LOG("%s", xr.error.c_str());
  return true;
}

XrPath path(const char* text) {
  XrPath result = XR_NULL_PATH;
  xrStringToPath(xr.instance, text, &result);
  return result;
}

bool hasExtension(const std::vector<XrExtensionProperties>& list, const char* name) {
  for (auto& e : list)
    if (strcmp(e.extensionName, name) == 0) return true;
  return false;
}

bool initLoader(JNIEnv* env, jobject activity) {
  PFN_xrInitializeLoaderKHR initialize = nullptr;
  if (XR_FAILED(xrGetInstanceProcAddr(XR_NULL_HANDLE, "xrInitializeLoaderKHR",
                                      reinterpret_cast<PFN_xrVoidFunction*>(&initialize))) || !initialize) {
    xr.error = "The OpenXR loader could not start.";
    return false;
  }
  JavaVM* vm = nullptr;
  env->GetJavaVM(&vm);
  XrLoaderInitInfoAndroidKHR info{XR_TYPE_LOADER_INIT_INFO_ANDROID_KHR};
  info.applicationVM = vm;
  info.applicationContext = activity;
  return !failed(initialize(reinterpret_cast<XrLoaderInitInfoBaseHeaderKHR*>(&info)), "start the OpenXR loader");
}

bool createInstance(JNIEnv* env, jobject activity) {
  uint32_t count = 0;
  if (failed(xrEnumerateInstanceExtensionProperties(nullptr, 0, &count, nullptr), "list its features")) return false;
  std::vector<XrExtensionProperties> list(count, {XR_TYPE_EXTENSION_PROPERTIES});
  xrEnumerateInstanceExtensionProperties(nullptr, count, &count, list.data());
  if (!hasExtension(list, XR_KHR_OPENGL_ES_ENABLE_EXTENSION_NAME)) {
    xr.error = "This headset's VR system doesn't support OpenGL ES apps.";
    return false;
  }
  std::vector<const char*> wanted = {XR_KHR_OPENGL_ES_ENABLE_EXTENSION_NAME};
  auto want = [&](const char* name) {
    bool found = hasExtension(list, name);
    if (found) wanted.push_back(name);
    return found;
  };
  bool androidInstance = want(XR_KHR_ANDROID_CREATE_INSTANCE_EXTENSION_NAME);
  xr.pico = want(XR_BD_CONTROLLER_INTERACTION_EXTENSION_NAME);
  xr.focus3 = want(XR_HTC_VIVE_FOCUS3_CONTROLLER_INTERACTION_EXTENSION_NAME);
  xr.cosmos = want(XR_HTC_VIVE_COSMOS_CONTROLLER_INTERACTION_EXTENSION_NAME);
  xr.hp = want(XR_EXT_HP_MIXED_REALITY_CONTROLLER_EXTENSION_NAME);
  xr.handProfile = want(XR_EXT_HAND_INTERACTION_EXTENSION_NAME);
  xr.handTracking = want(XR_EXT_HAND_TRACKING_EXTENSION_NAME);
  xr.handAim = xr.handTracking && want(XR_FB_HAND_TRACKING_AIM_EXTENSION_NAME);
  xr.handMesh = xr.handTracking && want(XR_FB_HAND_TRACKING_MESH_EXTENSION_NAME);
  xr.swipes = xr.handProfile && want(XR_META_HAND_TRACKING_MICROGESTURES_EXTENSION_NAME);
  xr.renderModels = want(XR_FB_RENDER_MODEL_EXTENSION_NAME);
  xr.standardModels = hasExtension(list, XR_EXT_INTERACTION_RENDER_MODEL_EXTENSION_NAME) && want(XR_EXT_UUID_EXTENSION_NAME) &&
                      want(XR_EXT_RENDER_MODEL_EXTENSION_NAME) && want(XR_EXT_INTERACTION_RENDER_MODEL_EXTENSION_NAME);
  xr.refreshRate = want(XR_FB_DISPLAY_REFRESH_RATE_EXTENSION_NAME);
  xr.performance = want(XR_EXT_PERFORMANCE_SETTINGS_EXTENSION_NAME);
  xr.film.cylinders = want(XR_KHR_COMPOSITION_LAYER_CYLINDER_EXTENSION_NAME);
  xr.film.settings = want(XR_FB_COMPOSITION_LAYER_SETTINGS_EXTENSION_NAME);
  std::string used;
  for (auto name : wanted) used += std::string(name) + " ";
  LOG("Using %s", used.c_str());

  JavaVM* vm = nullptr;
  env->GetJavaVM(&vm);
  XrInstanceCreateInfoAndroidKHR android{XR_TYPE_INSTANCE_CREATE_INFO_ANDROID_KHR};
  android.applicationVM = vm;
  android.applicationActivity = activity;

  XrInstanceCreateInfo info{XR_TYPE_INSTANCE_CREATE_INFO};
  if (androidInstance) info.next = &android;
  strcpy(info.applicationInfo.applicationName, "StormLight");
  strcpy(info.applicationInfo.engineName, "StormLight");
  info.applicationInfo.applicationVersion = 1;
  info.applicationInfo.apiVersion = XR_MAKE_VERSION(1, 0, 34);
  info.enabledExtensionCount = static_cast<uint32_t>(wanted.size());
  info.enabledExtensionNames = wanted.data();
  return !failed(xrCreateInstance(&info, &xr.instance), "start");
}

bool findSystem() {
  XrSystemGetInfo info{XR_TYPE_SYSTEM_GET_INFO};
  info.formFactor = XR_FORM_FACTOR_HEAD_MOUNTED_DISPLAY;
  if (failed(xrGetSystem(xr.instance, &info, &xr.system), "find the headset")) return false;
  XrSystemProperties properties{XR_TYPE_SYSTEM_PROPERTIES};
  XrSystemHandTrackingPropertiesEXT seesHands{XR_TYPE_SYSTEM_HAND_TRACKING_PROPERTIES_EXT};
  if (xr.handTracking) properties.next = &seesHands;
  XrSystemRenderModelPropertiesFB hasModels{XR_TYPE_SYSTEM_RENDER_MODEL_PROPERTIES_FB};
  hasModels.next = properties.next;
  if (xr.renderModels) properties.next = &hasModels;
  xrGetSystemProperties(xr.instance, xr.system, &properties);
  xr.name = properties.systemName;
  xr.handTracking = xr.handTracking && seesHands.supportsHandTracking;
  xr.renderModels = xr.renderModels && hasModels.supportsRenderModelLoading;
  xr.film.maxWidth = static_cast<int>(properties.graphicsProperties.maxSwapchainImageWidth);
  xr.film.maxHeight = static_cast<int>(properties.graphicsProperties.maxSwapchainImageHeight);
  uint32_t count = 0;
  XrEnvironmentBlendMode modes[8];
  if (XR_FAILED(xrEnumerateEnvironmentBlendModes(xr.instance, xr.system, XR_VIEW_CONFIGURATION_TYPE_PRIMARY_STEREO,
                                                 8, &count, modes)))
    count = 0;
  if (count > 8) count = 8;
  // The first is the one the headset prefers. A see-through headset may not offer an opaque one
  // at all, and asking for a mode it doesn't have fails every frame.
  bool opaque = false;
  for (uint32_t i = 0; i < count; i++) {
    if (modes[i] == XR_ENVIRONMENT_BLEND_MODE_ALPHA_BLEND) xr.passthrough = true;
    if (modes[i] == XR_ENVIRONMENT_BLEND_MODE_OPAQUE) opaque = true;
  }
  if (!opaque && count > 0) xr.blend = modes[0];
  return true;
}

bool createContext() {
  xr.display = eglGetDisplay(EGL_DEFAULT_DISPLAY);
  if (!eglInitialize(xr.display, nullptr, nullptr)) {
    xr.error = "The graphics system could not start.";
    return false;
  }
  const EGLint wanted[] = {EGL_RED_SIZE, 8, EGL_GREEN_SIZE, 8, EGL_BLUE_SIZE, 8, EGL_ALPHA_SIZE, 8,
                           EGL_DEPTH_SIZE, 0, EGL_STENCIL_SIZE, 0, EGL_SAMPLES, 0,
                           EGL_RENDERABLE_TYPE, EGL_OPENGL_ES3_BIT_KHR, EGL_SURFACE_TYPE, EGL_PBUFFER_BIT,
                           EGL_NONE};
  EGLint count = 0;
  if (!eglChooseConfig(xr.display, wanted, &xr.config, 1, &count) || count == 0) {
    xr.error = "The graphics system has no picture format this app can use.";
    return false;
  }
  const EGLint version[] = {EGL_CONTEXT_CLIENT_VERSION, 3, EGL_NONE};
  xr.context = eglCreateContext(xr.display, xr.config, EGL_NO_CONTEXT, version);
  const EGLint size[] = {EGL_WIDTH, 16, EGL_HEIGHT, 16, EGL_NONE};
  xr.surface = eglCreatePbufferSurface(xr.display, xr.config, size);
  if (xr.context == EGL_NO_CONTEXT || !eglMakeCurrent(xr.display, xr.surface, xr.surface, xr.context)) {
    xr.error = "OpenGL ES 3 could not start.";
    return false;
  }
  const char* extensions = reinterpret_cast<const char*>(glGetString(GL_EXTENSIONS));
  if (extensions && strstr(extensions, "GL_EXT_multisampled_render_to_texture")) {
    framebufferTextureMultisample = reinterpret_cast<PFNGLFRAMEBUFFERTEXTURE2DMULTISAMPLEEXTPROC>(
        eglGetProcAddress("glFramebufferTexture2DMultisampleEXT"));
    renderbufferStorageMultisample = reinterpret_cast<PFNGLRENDERBUFFERSTORAGEMULTISAMPLEEXTPROC>(
        eglGetProcAddress("glRenderbufferStorageMultisampleEXT"));
    xr.multisampled = framebufferTextureMultisample && renderbufferStorageMultisample;
  }
  if (extensions && strstr(extensions, "GL_OVR_multiview2") &&
      strstr(extensions, "GL_OVR_multiview_multisampled_render_to_texture"))
    framebufferTextureMultiview = reinterpret_cast<PFNGLFRAMEBUFFERTEXTUREMULTISAMPLEMULTIVIEWOVRPROC>(
        eglGetProcAddress("glFramebufferTextureMultisampleMultiviewOVR"));
  LOG("GL %s, %s, multisampled eyes: %d", glGetString(GL_VERSION), glGetString(GL_RENDERER), xr.multisampled);
  return true;
}

bool createSession() {
  PFN_xrGetOpenGLESGraphicsRequirementsKHR requirements = nullptr;
  xrGetInstanceProcAddr(xr.instance, "xrGetOpenGLESGraphicsRequirementsKHR",
                        reinterpret_cast<PFN_xrVoidFunction*>(&requirements));
  XrGraphicsRequirementsOpenGLESKHR needs{XR_TYPE_GRAPHICS_REQUIREMENTS_OPENGL_ES_KHR};
  if (!requirements || failed(requirements(xr.instance, xr.system, &needs), "check OpenGL ES support")) return false;

  XrGraphicsBindingOpenGLESAndroidKHR binding{XR_TYPE_GRAPHICS_BINDING_OPENGL_ES_ANDROID_KHR};
  binding.display = xr.display;
  binding.config = xr.config;
  binding.context = xr.context;
  XrSessionCreateInfo info{XR_TYPE_SESSION_CREATE_INFO};
  info.next = &binding;
  info.systemId = xr.system;
  if (failed(xrCreateSession(xr.instance, &info, &xr.session), "start a VR session")) return false;

  XrReferenceSpaceCreateInfo space{XR_TYPE_REFERENCE_SPACE_CREATE_INFO};
  space.poseInReferenceSpace.orientation.w = 1;
  space.referenceSpaceType = XR_REFERENCE_SPACE_TYPE_LOCAL;
  if (failed(xrCreateReferenceSpace(xr.session, &space, &xr.local), "track the headset")) return false;
  space.referenceSpaceType = XR_REFERENCE_SPACE_TYPE_VIEW;
  return !failed(xrCreateReferenceSpace(xr.session, &space, &xr.head), "track the headset");
}

template <typename F>
F function(const char* name) {
  F found = nullptr;
  xrGetInstanceProcAddr(xr.instance, name, reinterpret_cast<PFN_xrVoidFunction*>(&found));
  return found;
}

// The eyes keep full detail to their edges: with less of it there (XR_FB_foveation), thin gold trim shimmers more.

// Makes the images of an eye, or with [layers] 2 of both.
bool createImages(Eye& eye, int layers) {
  XrSwapchainCreateInfo info{XR_TYPE_SWAPCHAIN_CREATE_INFO};
  info.usageFlags = XR_SWAPCHAIN_USAGE_COLOR_ATTACHMENT_BIT | XR_SWAPCHAIN_USAGE_SAMPLED_BIT;
  info.format = GL_SRGB8_ALPHA8;
  info.sampleCount = 1;
  info.width = eye.width;
  info.height = eye.height;
  info.faceCount = 1;
  info.arraySize = layers;
  info.mipCount = 1;
  XrResult made = xrCreateSwapchain(xr.session, &info, &eye.chain);
  if (failed(made, "create the display images")) {
    eye.chain = XR_NULL_HANDLE;
    return false;
  }
  uint32_t images = 0;
  if (failed(xrEnumerateSwapchainImages(eye.chain, 0, &images, nullptr), "list the display images")) return false;
  std::vector<XrSwapchainImageOpenGLESKHR> list(images, {XR_TYPE_SWAPCHAIN_IMAGE_OPENGL_ES_KHR});
  if (images == 0 || failed(xrEnumerateSwapchainImages(eye.chain, images, &images,
                                                       reinterpret_cast<XrSwapchainImageBaseHeader*>(list.data())),
                            "list the display images")) {
    if (xr.error.empty()) xr.error = "The headset gave no display images.";
    return false;
  }
  for (uint32_t i = 0; i < images; i++) eye.textures.push_back(list[i].image);
  eye.framebuffers.resize(images);
  glGenFramebuffers(static_cast<GLsizei>(images), eye.framebuffers.data());
  return true;
}

void dropEyes() {
  for (auto& eye : xr.eyes) {
    if (!eye.framebuffers.empty())
      glDeleteFramebuffers(static_cast<GLsizei>(eye.framebuffers.size()), eye.framebuffers.data());
    if (eye.depth) glDeleteRenderbuffers(1, &eye.depth);
    if (eye.chain != XR_NULL_HANDLE) xrDestroySwapchain(eye.chain);
    Eye empty;
    empty.width = eye.width;
    empty.height = eye.height;
    eye = empty;
  }
  if (xr.depths) glDeleteTextures(1, &xr.depths);
  xr.depths = 0;
  xr.multiview = false;
}

// One set of images with a layer for each eye, drawn in one go. False where the headset can't: each
// eye then gets images of its own.
bool createBoth() {
  Eye& eye = xr.eyes[0];
  if (!framebufferTextureMultiview || eye.width != xr.eyes[1].width || eye.height != xr.eyes[1].height) return false;
  bool complete = createImages(eye, 2);
  if (complete) {
    glGenTextures(1, &xr.depths);
    glBindTexture(GL_TEXTURE_2D_ARRAY, xr.depths);
    glTexStorage3D(GL_TEXTURE_2D_ARRAY, 1, GL_DEPTH_COMPONENT24, eye.width, eye.height, 2);
    glBindTexture(GL_TEXTURE_2D_ARRAY, 0);
    for (size_t i = 0; i < eye.framebuffers.size() && complete; i++) {
      glBindFramebuffer(GL_FRAMEBUFFER, eye.framebuffers[i]);
      framebufferTextureMultiview(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, eye.textures[i], 0, 4, 0, 2);
      framebufferTextureMultiview(GL_FRAMEBUFFER, GL_DEPTH_ATTACHMENT, xr.depths, 0, 4, 0, 2);
      complete = glCheckFramebufferStatus(GL_FRAMEBUFFER) == GL_FRAMEBUFFER_COMPLETE;
    }
    glBindFramebuffer(GL_FRAMEBUFFER, 0);
    while (glGetError() != GL_NO_ERROR) {
    }
  }
  if (!complete) {
    LOG("Both eyes at once was refused; drawing them one by one.");
    dropEyes();
    xr.error.clear();
    return false;
  }
  xr.multiview = true;
  return true;
}

// Images for each eye by itself.
bool createEach() {
  for (int e = 0; e < 2; e++) {
    Eye& eye = xr.eyes[e];
    if (!createImages(eye, 1)) return false;
    const size_t images = eye.framebuffers.size();
    // One depth buffer per eye. With the extension, the 4x smoothing happens on the chip and
    // never has to be copied out, which matters on a phone-class graphics chip.
    glGenRenderbuffers(1, &eye.depth);
    // With smoothing first; a headset whose display images won't take it gets them plain instead.
    for (int attempt = 0; attempt < 2; attempt++) {
      glBindRenderbuffer(GL_RENDERBUFFER, eye.depth);
      if (xr.multisampled) renderbufferStorageMultisample(GL_RENDERBUFFER, 4, GL_DEPTH_COMPONENT24, eye.width, eye.height);
      else glRenderbufferStorage(GL_RENDERBUFFER, GL_DEPTH_COMPONENT24, eye.width, eye.height);
      bool complete = true;
      for (size_t i = 0; i < images && complete; i++) {
        glBindFramebuffer(GL_FRAMEBUFFER, eye.framebuffers[i]);
        if (xr.multisampled)
          framebufferTextureMultisample(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, eye.textures[i], 0, 4);
        else
          glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, eye.textures[i], 0);
        glFramebufferRenderbuffer(GL_FRAMEBUFFER, GL_DEPTH_ATTACHMENT, GL_RENDERBUFFER, eye.depth);
        complete = glCheckFramebufferStatus(GL_FRAMEBUFFER) == GL_FRAMEBUFFER_COMPLETE;
      }
      glBindFramebuffer(GL_FRAMEBUFFER, 0);
      while (glGetError() != GL_NO_ERROR) {
      }
      if (complete) break;
      // Both eyes are made the same way, so only the first can find this out.
      if (!xr.multisampled || e != 0) {
        xr.error = "The display images could not be drawn into.";
        return false;
      }
      LOG("Smoothed display images were refused; using plain ones.");
      xr.multisampled = false;
    }
  }
  return true;
}

bool createEyes() {
  uint32_t count = 0;
  XrViewConfigurationView views[2] = {{XR_TYPE_VIEW_CONFIGURATION_VIEW}, {XR_TYPE_VIEW_CONFIGURATION_VIEW}};
  if (failed(xrEnumerateViewConfigurationViews(xr.instance, xr.system, XR_VIEW_CONFIGURATION_TYPE_PRIMARY_STEREO,
                                               2, &count, views), "read the display size")) return false;
  uint32_t formatCount = 0;
  xrEnumerateSwapchainFormats(xr.session, 0, &formatCount, nullptr);
  std::vector<int64_t> formats(formatCount);
  xrEnumerateSwapchainFormats(xr.session, formatCount, &formatCount, formats.data());
  bool srgb = false;
  std::string offered;
  for (int64_t format : formats) {
    if (format == GL_SRGB8_ALPHA8) srgb = true;
    offered += std::to_string(format) + " ";
  }
  LOG("Colour formats offered: %s", offered.c_str());
  if (!srgb) {
    xr.error = "The headset doesn't offer a colour format this app can use.";
    return false;
  }
  for (int e = 0; e < 2; e++) {
    xr.eyes[e].width = static_cast<int>(views[e].recommendedImageRectWidth);
    xr.eyes[e].height = static_cast<int>(views[e].recommendedImageRectHeight);
  }
  return createBoth() || createEach();
}

XrAction action(const char* id, const char* label, XrActionType type) {
  XrActionCreateInfo info{XR_TYPE_ACTION_CREATE_INFO};
  strcpy(info.actionName, id);
  strcpy(info.localizedActionName, label);
  info.actionType = type;
  XrPath subactions[2] = {xr.hands[0].path, xr.hands[1].path};
  info.countSubactionPaths = 2;
  info.subactionPaths = subactions;
  XrAction result = XR_NULL_HANDLE;
  failed(xrCreateAction(xr.actions, &info, &result), "set up the controllers");
  return result;
}

struct Binding {
  XrAction action;
  const char* input;  // Below input/. A | separates the left and right hand's names.
};

bool suggest(const char* profile, std::initializer_list<Binding> inputs) {
  std::vector<XrActionSuggestedBinding> bindings;
  for (auto& b : inputs) {
    std::string input = b.input;
    auto bar = input.find('|');
    std::string left = bar == std::string::npos ? input : input.substr(0, bar);
    std::string right = bar == std::string::npos ? input : input.substr(bar + 1);
    bindings.push_back({b.action, path(("/user/hand/left/input/" + left).c_str())});
    bindings.push_back({b.action, path(("/user/hand/right/input/" + right).c_str())});
  }
  XrInteractionProfileSuggestedBinding info{XR_TYPE_INTERACTION_PROFILE_SUGGESTED_BINDING};
  // Every controller layout has this one; bare hands are drawn from their joints instead.
  if (strcmp(profile, "ext/hand_interaction_ext") != 0) {
    bindings.push_back({xr.held, path("/user/hand/left/input/grip/pose")});
    bindings.push_back({xr.held, path("/user/hand/right/input/grip/pose")});
  }
  info.interactionProfile = path((std::string("/interaction_profiles/") + profile).c_str());
  info.countSuggestedBindings = static_cast<uint32_t>(bindings.size());
  info.suggestedBindings = bindings.data();
  XrResult result = xrSuggestInteractionProfileBindings(xr.instance, &info);
  if (XR_FAILED(result)) LOG("Controller layout %s was refused (%d).", profile, result);
  return XR_SUCCEEDED(result);
}

bool createActions() {
  XrActionSetCreateInfo info{XR_TYPE_ACTION_SET_CREATE_INFO};
  strcpy(info.actionSetName, "remote");
  strcpy(info.localizedActionSetName, "Remote control");
  if (failed(xrCreateActionSet(xr.instance, &info, &xr.actions), "set up the controllers")) return false;
  xr.hands[0].path = path("/user/hand/left");
  xr.hands[1].path = path("/user/hand/right");
  xr.aim = action("aim", "Point", XR_ACTION_TYPE_POSE_INPUT);
  xr.held = action("held", "Where it is held", XR_ACTION_TYPE_POSE_INPUT);
  XrAction select = action("select", "Trigger", XR_ACTION_TYPE_BOOLEAN_INPUT);
  XrAction grip = action("grip", "Grip", XR_ACTION_TYPE_BOOLEAN_INPUT);
  XrAction main = action("main", "Lower button", XR_ACTION_TYPE_BOOLEAN_INPUT);
  XrAction back = action("back", "Upper button", XR_ACTION_TYPE_BOOLEAN_INPUT);
  XrAction press = action("stick_press", "Stick, pressed in", XR_ACTION_TYPE_BOOLEAN_INPUT);
  XrAction all[5] = {select, grip, main, back, press};
  std::copy(all, all + 5, xr.buttons);
  xr.stick = action("stick", "Scroll and resize", XR_ACTION_TYPE_VECTOR2F_INPUT);

  // The layout most controllers share: A and B on the right, X and Y on the left.
  auto common = [&](const char* profile, const char* trigger, const char* squeeze) {
    suggest(profile, {{xr.aim, "aim/pose"}, {select, trigger}, {main, "x/click|a/click"}, {back, "y/click|b/click"},
                      {grip, squeeze}, {xr.stick, "thumbstick"}, {press, "thumbstick/click"}});
  };
  xr.pulls[0] = action("trigger_pull", "Trigger, how far", XR_ACTION_TYPE_FLOAT_INPUT);
  xr.pulls[1] = action("grip_pull", "Grip, how far", XR_ACTION_TYPE_FLOAT_INPUT);
  suggest("oculus/touch_controller", {{xr.aim, "aim/pose"}, {select, "trigger/value"}, {main, "x/click|a/click"},
                                      {back, "y/click|b/click"}, {grip, "squeeze/value"}, {xr.stick, "thumbstick"},
                                      {press, "thumbstick/click"}, {xr.pulls[0], "trigger/value"},
                                      {xr.pulls[1], "squeeze/value"}});
  suggest("valve/index_controller", {{xr.aim, "aim/pose"}, {select, "trigger/click"}, {main, "a/click"},
                                     {back, "b/click"}, {grip, "squeeze/force"}, {xr.stick, "thumbstick"},
                                     {press, "thumbstick/click"}});
  suggest("htc/vive_controller", {{xr.aim, "aim/pose"}, {select, "trigger/click"}, {back, "menu/click"},
                                  {grip, "squeeze/click"}, {xr.stick, "trackpad"}, {press, "trackpad/click"}});
  suggest("microsoft/motion_controller", {{xr.aim, "aim/pose"}, {select, "trigger/value"}, {back, "menu/click"},
                                          {grip, "squeeze/click"}, {xr.stick, "thumbstick"},
                                          {press, "thumbstick/click"}});
  suggest("khr/simple_controller", {{xr.aim, "aim/pose"}, {select, "select/click"}, {back, "menu/click"}});
  if (xr.pico) {
    common("bytedance/pico4_controller", "trigger/value", "squeeze/value");
    common("bytedance/pico_neo3_controller", "trigger/value", "squeeze/value");
    suggest("bytedance/pico_g3_controller", {{xr.aim, "aim/pose"}, {select, "trigger/value"}, {back, "menu/click"},
                                             {xr.stick, "thumbstick"}, {press, "thumbstick/click"}});
  }
  if (xr.focus3) common("htc/vive_focus3_controller", "trigger/value", "squeeze/click");
  if (xr.cosmos) common("htc/vive_cosmos_controller", "trigger/value", "squeeze/click");
  if (xr.hp) common("hp/mixed_reality_controller", "trigger/value", "squeeze/value");
  // Only where a bare hand points: its pinches are read from its fingers (see readHand).
  if (xr.swipes) {
    const char* names[5] = {"thumb_left", "thumb_right", "thumb_forward", "thumb_back", "thumb_tap"};
    const char* titles[5] = {"Thumb swiped left", "Thumb swiped right", "Thumb swiped forward", "Thumb swiped back",
                             "Thumb tapped"};
    for (int i = 0; i < 5; i++) xr.thumbs[i] = action(names[i], titles[i], XR_ACTION_TYPE_BOOLEAN_INPUT);
    xr.swipes = suggest("ext/hand_interaction_ext",
                        {{xr.aim, "aim/pose"}, {xr.thumbs[0], "swipe_left_meta/click"},
                         {xr.thumbs[1], "swipe_right_meta/click"}, {xr.thumbs[2], "swipe_forward_meta/click"},
                         {xr.thumbs[3], "swipe_backward_meta/click"}, {xr.thumbs[4], "tap_thumb_meta/click"}});
    LOG("Thumb gestures: %d", xr.swipes);
  }
  if (xr.handProfile && !xr.swipes) suggest("ext/hand_interaction_ext", {{xr.aim, "aim/pose"}});
  xr.handPath = path("/interaction_profiles/ext/hand_interaction_ext");
  xr.simplePath = path("/interaction_profiles/khr/simple_controller");

  XrSessionActionSetsAttachInfo attach{XR_TYPE_SESSION_ACTION_SETS_ATTACH_INFO};
  attach.countActionSets = 1;
  attach.actionSets = &xr.actions;
  if (failed(xrAttachSessionActionSets(xr.session, &attach), "set up the controllers")) return false;
  for (auto& hand : xr.hands) {
    XrActionSpaceCreateInfo space{XR_TYPE_ACTION_SPACE_CREATE_INFO};
    space.action = xr.aim;
    space.subactionPath = hand.path;
    space.poseInActionSpace.orientation.w = 1;
    if (failed(xrCreateActionSpace(xr.session, &space, &hand.aim), "track the controllers")) return false;
    space.action = xr.held;
    if (failed(xrCreateActionSpace(xr.session, &space, &hand.grip), "track the controllers")) return false;
  }
  return true;
}

// Three refreshes for every frame of a 24 fps film, and the speed to keep that up through one.
// Both are wishes: a headset that won't have them carries on as it was.
void settleIn() {
  if (xr.refreshRate) {
    auto list = function<PFN_xrEnumerateDisplayRefreshRatesFB>("xrEnumerateDisplayRefreshRatesFB");
    auto ask = function<PFN_xrRequestDisplayRefreshRateFB>("xrRequestDisplayRefreshRateFB");
    uint32_t count = 0;
    if (list && ask && XR_SUCCEEDED(list(xr.session, 0, &count, nullptr)) && count > 0) {
      std::vector<float> rates(count);
      if (XR_SUCCEEDED(list(xr.session, count, &count, rates.data())))
        for (float rate : rates)
          if (std::fabs(rate - 72) < 0.5f) LOG("Asked for 72 Hz (%d)", ask(xr.session, rate));
    }
  }
  if (xr.performance) {
    auto set = function<PFN_xrPerfSettingsSetPerformanceLevelEXT>("xrPerfSettingsSetPerformanceLevelEXT");
    if (set) {
      XrResult cpu = set(xr.session, XR_PERF_SETTINGS_DOMAIN_CPU_EXT, XR_PERF_SETTINGS_LEVEL_SUSTAINED_HIGH_EXT);
      XrResult gpu = set(xr.session, XR_PERF_SETTINGS_DOMAIN_GPU_EXT, XR_PERF_SETTINGS_LEVEL_SUSTAINED_HIGH_EXT);
      LOG("Asked for steady high speed (%d, %d)", cpu, gpu);
    }
  }
}

void changeState(XrSessionState state) {
  xr.state = state;
  switch (state) {
    case XR_SESSION_STATE_READY: {
      XrSessionBeginInfo info{XR_TYPE_SESSION_BEGIN_INFO};
      info.primaryViewConfigurationType = XR_VIEW_CONFIGURATION_TYPE_PRIMARY_STEREO;
      if (!failed(xrBeginSession(xr.session, &info), "start showing pictures")) {
        xr.running = true;
        settleIn();
      }
      // Without that there is nothing to wait for: the app ends with the reason, not a black screen.
      else xr.lost = true;
      break;
    }
    case XR_SESSION_STATE_STOPPING:
      xr.running = false;
      xrEndSession(xr.session);
      break;
    case XR_SESSION_STATE_EXITING:
    case XR_SESSION_STATE_LOSS_PENDING:
      xr.lost = true;
      break;
    default:
      break;
  }
}

// Writes a pose as position then orientation, 7 floats.
float* putPose(float* out, const XrPosef& pose) {
  *out++ = pose.position.x;
  *out++ = pose.position.y;
  *out++ = pose.position.z;
  *out++ = pose.orientation.x;
  *out++ = pose.orientation.y;
  *out++ = pose.orientation.z;
  *out++ = pose.orientation.w;
  return out;
}

bool locate(XrSpace space, XrPosef* pose) {
  XrSpaceLocation location{XR_TYPE_SPACE_LOCATION};
  if (XR_FAILED(xrLocateSpace(space, xr.local, xr.time, &location))) return false;
  const XrSpaceLocationFlags needed = XR_SPACE_LOCATION_ORIENTATION_VALID_BIT | XR_SPACE_LOCATION_POSITION_VALID_BIT;
  if ((location.locationFlags & needed) != needed) return false;
  *pose = location.pose;
  return true;
}

XrVector3f operator-(XrVector3f a, XrVector3f b) { return {a.x - b.x, a.y - b.y, a.z - b.z}; }
float length(XrVector3f v) { return std::sqrt(v.x * v.x + v.y * v.y + v.z * v.z); }

// Makes the trackers, again every few seconds until it works: some headsets first ask the viewer
// whether the app may see their hands.
void makeTrackers() {
  if (!xr.handTracking || xr.time < xr.nextTrackerTry) return;
  if (xr.hands[0].tracker != XR_NULL_HANDLE && xr.hands[1].tracker != XR_NULL_HANDLE) return;
  bool first = xr.nextTrackerTry == 0;
  xr.nextTrackerTry = xr.time + 3000000000LL;
  auto create = function<PFN_xrCreateHandTrackerEXT>("xrCreateHandTrackerEXT");
  if (!create) return;
  for (int h = 0; h < 2; h++) {
    if (xr.hands[h].tracker != XR_NULL_HANDLE) continue;
    XrHandTrackerCreateInfoEXT info{XR_TYPE_HAND_TRACKER_CREATE_INFO_EXT};
    info.hand = h == 0 ? XR_HAND_LEFT_EXT : XR_HAND_RIGHT_EXT;
    info.handJointSet = XR_HAND_JOINT_SET_DEFAULT_EXT;
    XrResult result = create(xr.session, &info, &xr.hands[h].tracker);
    if (XR_FAILED(result)) xr.hands[h].tracker = XR_NULL_HANDLE;
    if (first || XR_SUCCEEDED(result)) LOG("Hand tracker %d: %d", h, result);
  }
}

// Fetches the headset's own model of a hand, which looks like the hands in its menus.
void fetchMesh(int h) {
  Hand& hand = xr.hands[h];
  if (!xr.handMesh || !hand.corners.empty() || hand.meshTries >= 5) return;
  hand.meshTries++;
  auto get = function<PFN_xrGetHandMeshFB>("xrGetHandMeshFB");
  XrHandTrackingMeshFB mesh{XR_TYPE_HAND_TRACKING_MESH_FB};
  XrResult result = get ? get(hand.tracker, &mesh) : XR_ERROR_FUNCTION_UNSUPPORTED;
  if (XR_FAILED(result) || mesh.jointCountOutput == 0 || mesh.vertexCountOutput == 0 || mesh.indexCountOutput < 3) {
    LOG("Hand model %d isn't there (%d)", h, result);
    return;
  }
  const uint32_t joints = mesh.jointCountOutput, vertices = mesh.vertexCountOutput, indices = mesh.indexCountOutput;
  std::vector<XrPosef> bind(joints);
  std::vector<float> radii(joints);
  std::vector<XrHandJointEXT> parents(joints);
  std::vector<XrVector2f> uvs(vertices);
  hand.points.resize(vertices);
  hand.normals.resize(vertices);
  hand.jointsOf.resize(vertices);
  hand.weights.resize(vertices);
  std::vector<int16_t> corners(indices);
  mesh.jointCapacityInput = joints;
  mesh.jointBindPoses = bind.data();
  mesh.jointRadii = radii.data();
  mesh.jointParents = parents.data();
  mesh.vertexCapacityInput = vertices;
  mesh.vertexPositions = hand.points.data();
  mesh.vertexNormals = hand.normals.data();
  mesh.vertexUVs = uvs.data();
  mesh.vertexBlendIndices = hand.jointsOf.data();
  mesh.vertexBlendWeights = hand.weights.data();
  mesh.indexCapacityInput = indices;
  mesh.indices = corners.data();
  result = get(hand.tracker, &mesh);
  LOG("Hand model %d: %u points, %u triangles, %u joints (%d)", h, vertices, indices / 3, joints, result);
  if (XR_FAILED(result) || joints > XR_HAND_JOINT_COUNT_EXT) return;
  for (int16_t c : corners)
    if (c < 0 || static_cast<uint32_t>(c) >= vertices) return;
  corners.resize(indices / 3 * 3);
  hand.bind = bind;
  hand.corners = corners;
}

XrVector3f turned(const XrQuaternionf& q, XrVector3f v) {
  XrVector3f t = {2 * (q.y * v.z - q.z * v.y), 2 * (q.z * v.x - q.x * v.z), 2 * (q.x * v.y - q.y * v.x)};
  return {v.x + q.w * t.x + q.y * t.z - q.z * t.y, v.y + q.w * t.y + q.z * t.x - q.x * t.z,
          v.z + q.w * t.z + q.x * t.y - q.y * t.x};
}

// Closed below [on] apart, and open again only past [off], so a pinch doesn't flutter.
bool pinched(bool before, float apart, float on, float off) { return apart < (before ? off : on); }

// Whether a hand that isn't seen as a bare one has a controller, rather than being out of sight.
bool holdsController(int h) {
  XrInteractionProfileState profile{XR_TYPE_INTERACTION_PROFILE_STATE};
  if (XR_FAILED(xrGetCurrentInteractionProfile(xr.session, xr.hands[h].path, &profile))) return true;
  if (profile.interactionProfile == XR_NULL_PATH) return false;
  // (Without hand tracking, the pointer is all there is of a hand, and is worth showing.)
  return profile.interactionProfile != xr.handPath || !xr.handTracking;
}

// Reads a hand that holds no controller: where it points, its pinches and its joints. Returns
// whether there is one. [aimed]: [pose] already says where it points.
bool readHand(int h, bool aimed, const XrPosef* head, XrPosef* pose, int* buttons, float* joints) {
  Hand& hand = xr.hands[h];
  if (hand.tracker == XR_NULL_HANDLE) return false;
  // Headsets also make up finger positions round a controller that is being held.
  XrInteractionProfileState profile{XR_TYPE_INTERACTION_PROFILE_STATE};
  if (XR_SUCCEEDED(xrGetCurrentInteractionProfile(xr.session, hand.path, &profile)) &&
      profile.interactionProfile != XR_NULL_PATH && profile.interactionProfile != xr.handPath &&
      profile.interactionProfile != xr.simplePath)
    return false;
  if (!xr.findJoints) xr.findJoints = function<PFN_xrLocateHandJointsEXT>("xrLocateHandJointsEXT");
  if (!xr.findJoints) return false;
  XrHandJointLocationEXT found[XR_HAND_JOINT_COUNT_EXT] = {};
  XrHandTrackingAimStateFB aim{XR_TYPE_HAND_TRACKING_AIM_STATE_FB};
  XrHandJointLocationsEXT all{XR_TYPE_HAND_JOINT_LOCATIONS_EXT};
  XrHandTrackingScaleFB scale{XR_TYPE_HAND_TRACKING_SCALE_FB};
  scale.sensorOutput = scale.currentOutput = scale.overrideValueInput = 1;
  if (xr.handMesh) all.next = &scale;
  if (xr.handAim) {
    aim.next = all.next;
    all.next = &aim;
  }
  all.jointCount = XR_HAND_JOINT_COUNT_EXT;
  all.jointLocations = found;
  XrHandJointsLocateInfoEXT info{XR_TYPE_HAND_JOINTS_LOCATE_INFO_EXT};
  info.baseSpace = xr.local;
  info.time = xr.time;
  if (XR_FAILED(xr.findJoints(hand.tracker, &info, &all)) || !all.isActive ||
      !(found[XR_HAND_JOINT_INDEX_TIP_EXT].locationFlags & XR_SPACE_LOCATION_POSITION_VALID_BIT)) {
    hand.pinch = hand.middlePinch = false;
    hand.pointing = {0, 0, 0};
    return false;
  }
  for (int j = 0; j < XR_HAND_JOINT_COUNT_EXT; j++) {
    hand.joints[j] = found[j].pose;
    joints[j * 4] = found[j].pose.position.x;
    joints[j * 4 + 1] = found[j].pose.position.y;
    joints[j * 4 + 2] = found[j].pose.position.z;
    joints[j * 4 + 3] = found[j].radius;
  }
  hand.size = scale.currentOutput > 0.3f && scale.currentOutput < 3 ? scale.currentOutput : 1;
  fetchMesh(h);
  XrVector3f thumb = found[XR_HAND_JOINT_THUMB_TIP_EXT].pose.position;
  const float indexApart = length(found[XR_HAND_JOINT_INDEX_TIP_EXT].pose.position - thumb);
  const float middleApart = length(found[XR_HAND_JOINT_MIDDLE_TIP_EXT].pose.position - thumb);
  const bool wasMiddle = hand.middlePinch;
  hand.pinch = pinched(hand.pinch, indexApart, 0.018f, 0.032f);
  // The middle finger is often partly hidden, so it needn't come as close.
  hand.middlePinch = pinched(hand.middlePinch, middleApart, 0.022f, 0.036f);
  if (aim.status & XR_HAND_TRACKING_AIM_COMPUTED_BIT_FB) {
    hand.pinch = aim.status & XR_HAND_TRACKING_AIM_INDEX_PINCHING_BIT_FB;
    hand.middlePinch = hand.middlePinch || (aim.status & XR_HAND_TRACKING_AIM_MIDDLE_PINCHING_BIT_FB);
    // The palm turned to the face calls the headset's own menu: that pinch isn't for the app.
    if (aim.status & XR_HAND_TRACKING_AIM_SYSTEM_GESTURE_BIT_FB) hand.pinch = hand.middlePinch = false;
  }
  // A closing hand can bring both fingertips to the thumb: the one that is clearly nearer is meant,
  // and the finger that pinches already keeps it when they are about the same.
  if (hand.pinch && hand.middlePinch) {
    const bool middle = middleApart + (wasMiddle ? -0.006f : 0.006f) < indexApart;
    hand.pinch = !middle;
    hand.middlePinch = middle;
  }
  // Pinching is the trigger, and with the middle finger the upper button (B or Y).
  *buttons = (hand.pinch ? 1 : 0) | (hand.middlePinch ? 8 : 0);
  if (aimed) return true;
  if (aim.status & XR_HAND_TRACKING_AIM_VALID_BIT_FB) {
    *pose = aim.aimPose;
    return true;
  }
  // No pointer from the headset: one from about the shoulder through the knuckle, as they do it.
  XrVector3f knuckle = found[XR_HAND_JOINT_INDEX_PROXIMAL_EXT].pose.position;
  if (!head) return false;
  const XrQuaternionf& q = head->orientation;
  float yaw = std::atan2(2 * (q.x * q.z + q.w * q.y), 1 - 2 * (q.x * q.x + q.y * q.y));
  float side = h == 0 ? -0.16f : 0.16f;
  XrVector3f shoulder = {head->position.x + side * std::cos(yaw), head->position.y - 0.18f,
                         head->position.z - side * std::sin(yaw)};
  XrVector3f way = knuckle - shoulder;
  float size = std::max(length(way), 0.01f);
  // Eased a little, to hide a tremble.
  float ease = length(hand.pointing) < 0.5f ? 1 : 0.35f;
  way = {hand.pointing.x + (way.x / size - hand.pointing.x) * ease,
         hand.pointing.y + (way.y / size - hand.pointing.y) * ease,
         hand.pointing.z + (way.z / size - hand.pointing.z) * ease};
  size = std::max(length(way), 0.01f);
  way = {way.x / size, way.y / size, way.z / size};
  hand.pointing = way;
  float turn = std::atan2(-way.x, -way.z) / 2;
  float lift = std::asin(std::clamp(way.y, -1.0f, 1.0f)) / 2;
  pose->position = knuckle;
  pose->orientation = {std::cos(turn) * std::sin(lift), std::sin(turn) * std::cos(lift),
                       -std::sin(turn) * std::sin(lift), std::cos(turn) * std::cos(lift)};
  return true;
}

void dropFilm() {
  Film& film = xr.film;
  if (!film.framebuffers.empty())
    glDeleteFramebuffers(static_cast<GLsizei>(film.framebuffers.size()), film.framebuffers.data());
  film.framebuffers.clear();
  film.textures.clear();
  if (film.chain != XR_NULL_HANDLE) xrDestroySwapchain(film.chain);
  film.chain = XR_NULL_HANDLE;
  film.ready = false;
}

// Makes the film's own images. False when the headset won't have them.
bool makeFilm(int width, int height) {
  Film& film = xr.film;
  dropFilm();
  film.width = width;
  film.height = height;
  // Smaller copies too, for a picture finer than the display; without them where refused.
  for (int levels : {3, 1}) {
    XrSwapchainCreateInfo info{XR_TYPE_SWAPCHAIN_CREATE_INFO};
    info.usageFlags = XR_SWAPCHAIN_USAGE_COLOR_ATTACHMENT_BIT | XR_SWAPCHAIN_USAGE_SAMPLED_BIT |
                      XR_SWAPCHAIN_USAGE_TRANSFER_DST_BIT;
    info.format = GL_SRGB8_ALPHA8;
    info.sampleCount = 1;
    info.width = width;
    info.height = height;
    info.faceCount = 1;
    info.arraySize = 1;
    info.mipCount = levels;
    film.levels = levels;
    if (XR_SUCCEEDED(xrCreateSwapchain(xr.session, &info, &film.chain))) break;
    film.chain = XR_NULL_HANDLE;
  }
  if (film.chain == XR_NULL_HANDLE) return false;
  uint32_t count = 0;
  xrEnumerateSwapchainImages(film.chain, 0, &count, nullptr);
  std::vector<XrSwapchainImageOpenGLESKHR> list(count, {XR_TYPE_SWAPCHAIN_IMAGE_OPENGL_ES_KHR});
  if (count == 0 || XR_FAILED(xrEnumerateSwapchainImages(film.chain, count, &count,
                                                         reinterpret_cast<XrSwapchainImageBaseHeader*>(list.data()))))
    return false;
  film.framebuffers.resize(count);
  glGenFramebuffers(static_cast<GLsizei>(count), film.framebuffers.data());
  bool complete = true;
  for (uint32_t i = 0; i < count; i++) {
    film.textures.push_back(list[i].image);
    glBindFramebuffer(GL_FRAMEBUFFER, film.framebuffers[i]);
    glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, list[i].image, 0);
    complete = complete && glCheckFramebufferStatus(GL_FRAMEBUFFER) == GL_FRAMEBUFFER_COMPLETE;
  }
  glBindFramebuffer(GL_FRAMEBUFFER, 0);
  LOG("Film layer %dx%d, %u images, %d levels, usable: %d", width, height, count, film.levels, complete);
  return complete;
}

XrActionStateGetInfo request(XrAction action, XrPath hand) {
  XrActionStateGetInfo info{XR_TYPE_ACTION_STATE_GET_INFO};
  info.action = action;
  info.subactionPath = hand;
  return info;
}

float button(bool live, XrAction action, XrPath hand) {
  if (!live) return 0;
  XrActionStateBoolean value{XR_TYPE_ACTION_STATE_BOOLEAN};
  XrActionStateGetInfo info = request(action, hand);
  return XR_SUCCEEDED(xrGetActionStateBoolean(xr.session, &info, &value)) && value.isActive && value.currentState ? 1 : 0;
}

// The model of the controller in hand [h], the standard way: from any headset that knows it, whatever controller
// is really in use, with its moving parts. False when there is none (yet).
bool standardModel(int h, const jlong* have, jlong* now, std::vector<uint8_t>& bytes) {
  auto list = function<PFN_xrEnumerateInteractionRenderModelIdsEXT>("xrEnumerateInteractionRenderModelIdsEXT");
  auto whose = function<PFN_xrGetRenderModelPoseTopLevelUserPathEXT>("xrGetRenderModelPoseTopLevelUserPathEXT");
  auto create = function<PFN_xrCreateRenderModelEXT>("xrCreateRenderModelEXT");
  auto drop = function<PFN_xrDestroyRenderModelEXT>("xrDestroyRenderModelEXT");
  auto describe = function<PFN_xrGetRenderModelPropertiesEXT>("xrGetRenderModelPropertiesEXT");
  auto place = function<PFN_xrCreateRenderModelSpaceEXT>("xrCreateRenderModelSpaceEXT");
  auto open = function<PFN_xrCreateRenderModelAssetEXT>("xrCreateRenderModelAssetEXT");
  auto close = function<PFN_xrDestroyRenderModelAssetEXT>("xrDestroyRenderModelAssetEXT");
  auto read = function<PFN_xrGetRenderModelAssetDataEXT>("xrGetRenderModelAssetDataEXT");
  auto names = function<PFN_xrGetRenderModelAssetPropertiesEXT>("xrGetRenderModelAssetPropertiesEXT");
  if (!list || !whose || !create || !drop || !describe || !place || !open || !close || !read || !names) return false;
  XrInteractionRenderModelIdsEnumerateInfoEXT any{XR_TYPE_INTERACTION_RENDER_MODEL_IDS_ENUMERATE_INFO_EXT};
  uint32_t count = 0;
  if (XR_FAILED(list(xr.session, &any, 0, &count, nullptr)) || count == 0) return false;
  std::vector<XrRenderModelIdEXT> ids(count);
  if (XR_FAILED(list(xr.session, &any, count, &count, ids.data()))) return false;
  const XrPath sides[2] = {xr.hands[0].path, xr.hands[1].path};
  for (uint32_t i = 0; i < count; i++) {
    XrRenderModelCreateInfoEXT info{XR_TYPE_RENDER_MODEL_CREATE_INFO_EXT};
    info.renderModelId = ids[i];
    XrRenderModelEXT handle = XR_NULL_HANDLE;
    if (XR_FAILED(create(xr.session, &info, &handle))) continue;
    XrInteractionRenderModelTopLevelUserPathGetInfoEXT ask{XR_TYPE_INTERACTION_RENDER_MODEL_TOP_LEVEL_USER_PATH_GET_INFO_EXT};
    ask.topLevelUserPathCount = 2;
    ask.topLevelUserPaths = sides;
    XrPath side = XR_NULL_PATH;
    XrRenderModelPropertiesGetInfoEXT about{XR_TYPE_RENDER_MODEL_PROPERTIES_GET_INFO_EXT};
    XrRenderModelPropertiesEXT properties{XR_TYPE_RENDER_MODEL_PROPERTIES_EXT};
    XrRenderModelSpaceCreateInfoEXT where{XR_TYPE_RENDER_MODEL_SPACE_CREATE_INFO_EXT};
    where.renderModel = handle;
    XrRenderModelAssetCreateInfoEXT from{XR_TYPE_RENDER_MODEL_ASSET_CREATE_INFO_EXT};
    XrRenderModelAssetEXT asset = XR_NULL_HANDLE;
    auto model = std::make_unique<Model>();
    model->handle = handle;
    bool ok = XR_SUCCEEDED(whose(handle, &ask, &side)) && side == sides[h] &&
              XR_SUCCEEDED(describe(handle, &about, &properties));
    from.cacheId = properties.cacheId;
    // (The file may take the headset a moment: the app asks again.)
    ok = ok && XR_SUCCEEDED(open(xr.session, &from, &asset));
    if (ok && properties.animatableNodeCount > 0) {
      std::vector<XrRenderModelAssetNodePropertiesEXT> parts(properties.animatableNodeCount);
      XrRenderModelAssetPropertiesGetInfoEXT which{XR_TYPE_RENDER_MODEL_ASSET_PROPERTIES_GET_INFO_EXT};
      XrRenderModelAssetPropertiesEXT told{XR_TYPE_RENDER_MODEL_ASSET_PROPERTIES_EXT};
      told.nodePropertyCount = properties.animatableNodeCount;
      told.nodeProperties = parts.data();
      ok = XR_SUCCEEDED(names(asset, &which, &told));
      for (auto& part : parts) model->parts.emplace_back(part.uniqueName, strnlen(part.uniqueName, sizeof(part.uniqueName)));
    }
    memcpy(now, properties.cacheId.data, XR_UUID_SIZE_EXT);
    if (ok && !std::equal(now, now + 2, have)) {
      XrRenderModelAssetDataGetInfoEXT all{XR_TYPE_RENDER_MODEL_ASSET_DATA_GET_INFO_EXT};
      XrRenderModelAssetDataEXT data{XR_TYPE_RENDER_MODEL_ASSET_DATA_EXT};
      ok = XR_SUCCEEDED(read(asset, &all, &data)) && data.bufferCountOutput > 0;
      if (ok) {
        bytes.resize(data.bufferCountOutput);
        data.bufferCapacityInput = data.bufferCountOutput;
        data.buffer = bytes.data();
        ok = XR_SUCCEEDED(read(asset, &all, &data));
      }
    }
    ok = ok && XR_SUCCEEDED(place(xr.session, &where, &model->space));
    if (asset != XR_NULL_HANDLE) close(asset);
    if (!ok) {
      drop(handle);
      bytes.clear();
      continue;
    }
    LOG("Controller model %d, the standard way: %zu bytes, %zu moving parts", h, bytes.size(), model->parts.size());
    // The graphics thread may still be using the one before, so that goes with the session.
    xr.modelState = function<PFN_xrGetRenderModelStateEXT>("xrGetRenderModelStateEXT");
    if (!xr.modelState) model->parts.clear();
    current[h].store(model.get());
    std::lock_guard<std::mutex> lock(modelsLock);
    models.push_back(std::move(model));
    return true;
  }
  return false;
}

// The same from Meta's own system, which knows only its own controllers. They are placed by the grip.
bool metaModel(int h, const jlong* have, jlong* now, std::vector<uint8_t>& bytes) {
  auto list = function<PFN_xrEnumerateRenderModelPathsFB>("xrEnumerateRenderModelPathsFB");
  auto describe = function<PFN_xrGetRenderModelPropertiesFB>("xrGetRenderModelPropertiesFB");
  auto load = function<PFN_xrLoadRenderModelFB>("xrLoadRenderModelFB");
  if (!list || !describe || !load) return false;
  // A path may only be asked about once the headset has listed it.
  uint32_t count = 0;
  if (XR_FAILED(list(xr.session, 0, &count, nullptr)) || count == 0) return false;
  std::vector<XrRenderModelPathInfoFB> paths(count, {XR_TYPE_RENDER_MODEL_PATH_INFO_FB});
  if (XR_FAILED(list(xr.session, count, &count, paths.data()))) return false;
  const XrPath wanted = path(h == 0 ? "/model_fb/controller/left" : "/model_fb/controller/right");
  bool offered = false;
  for (uint32_t i = 0; i < count; i++) offered = offered || paths[i].path == wanted;
  if (!offered) return false;

  XrRenderModelCapabilitiesRequestFB able{XR_TYPE_RENDER_MODEL_CAPABILITIES_REQUEST_FB};
  able.flags = XR_RENDER_MODEL_SUPPORTS_GLTF_2_0_SUBSET_1_BIT_FB | XR_RENDER_MODEL_SUPPORTS_GLTF_2_0_SUBSET_2_BIT_FB;
  XrRenderModelPropertiesFB model{XR_TYPE_RENDER_MODEL_PROPERTIES_FB};
  model.next = &able;
  XrResult result = describe(xr.session, wanted, &model);
  if (result != XR_SUCCESS || model.modelKey == XR_NULL_RENDER_MODEL_KEY_FB) {
    LOG("Controller model %d isn't there (%d)", h, result);
    return false;
  }
  now[0] = static_cast<jlong>(model.modelKey);
  now[1] = static_cast<jlong>(model.modelVersion);
  if (std::equal(now, now + 2, have)) return true;

  XrRenderModelLoadInfoFB info{XR_TYPE_RENDER_MODEL_LOAD_INFO_FB};
  info.modelKey = model.modelKey;
  XrRenderModelBufferFB buffer{XR_TYPE_RENDER_MODEL_BUFFER_FB};
  result = load(xr.session, &info, &buffer);
  if (result == XR_SUCCESS && buffer.bufferCountOutput > 0) {
    bytes.resize(buffer.bufferCountOutput);
    buffer.bufferCapacityInput = buffer.bufferCountOutput;
    buffer.buffer = bytes.data();
    result = load(xr.session, &info, &buffer);
  }
  LOG("Controller model %d: %.*s, version %u, %zu bytes (%d)", h, XR_MAX_RENDER_MODEL_NAME_SIZE_FB, model.modelName,
      model.modelVersion, bytes.size(), result);
  if (result != XR_SUCCESS) bytes.clear();
  return !bytes.empty();
}

}  // namespace

// The layout of the frame array, which XrHeadset.kt reads.
// (FRAME_SIZE here and the array XrHeadset.kt makes must agree.)
//   0 should render, 1 views valid, 2 head valid, 3-9 head pose
//   10 + 11 * eye: pose (7), then the field of view: left, right, up, down
//   32 + 12 * hand: valid, aim pose (7), buttons held as PadButton bits (-1 while another app has
//   them), stick x, stick y, 0 or for a bare hand 1 + its thumb
//   gestures (left 1, right 2, forward 4, back 8, tap 16)
//   56 + 104 * hand: a bare hand's 26 joints, each a position and a radius
//   264 + 8 * hand: valid, pose of the held controller (7)
static constexpr int GRIPS = 56 + 2 * 4 * XR_HAND_JOINT_COUNT_EXT;
static constexpr int FRAME_SIZE = GRIPS + 2 * 8 + 2 * 2;

extern "C" {

JNIEXPORT jstring JNICALL Java_app_stormlight_xr_XrNative_create(JNIEnv* env, jclass, jobject activity) {
  // One headset at a time: starting over the top of a session still in use would leave two
  // threads driving it, and the first to finish would pull it out from under the other.
  if (xr.instance != XR_NULL_HANDLE || xr.activity != nullptr)
    return env->NewStringUTF("StormLight is still closing. Open it again in a moment.");
  xr = State();
  xr.activity = env->NewGlobalRef(activity);
  bool ok = initLoader(env, xr.activity) && createInstance(env, xr.activity) && findSystem() && createContext() &&
            createSession() && createEyes() && createActions();
  if (ok) {
    LOG("Headset %s, passthrough %d, eyes %dx%d, both at once %d", xr.name.c_str(), xr.passthrough, xr.eyes[0].width,
        xr.eyes[0].height, xr.multiview);
    return nullptr;
  }
  return env->NewStringUTF(xr.error.empty() ? "The VR system could not start." : xr.error.c_str());
}

JNIEXPORT jintArray JNICALL Java_app_stormlight_xr_XrNative_info(JNIEnv* env, jclass) {
  jint values[6] = {xr.eyes[0].width, xr.eyes[0].height, xr.passthrough, xr.multisampled, xr.film.cylinders, xr.multiview};
  jintArray result = env->NewIntArray(6);
  env->SetIntArrayRegion(result, 0, 6, values);
  return result;
}

JNIEXPORT jstring JNICALL Java_app_stormlight_xr_XrNative_name(JNIEnv* env, jclass) {
  return env->NewStringUTF(xr.name.c_str());
}

// Returns running (bit 0), lost (bit 1), recentred since last asked (bit 2), other controllers since
// last asked (bit 3), and the session state from bit 8.
JNIEXPORT jint JNICALL Java_app_stormlight_xr_XrNative_poll(JNIEnv*, jclass) {
  XrEventDataBuffer event{XR_TYPE_EVENT_DATA_BUFFER};
  while (xrPollEvent(xr.instance, &event) == XR_SUCCESS) {
    switch (event.type) {
      case XR_TYPE_EVENT_DATA_INSTANCE_LOSS_PENDING:
        xr.lost = true;
        break;
      case XR_TYPE_EVENT_DATA_SESSION_STATE_CHANGED:
        changeState(reinterpret_cast<XrEventDataSessionStateChanged*>(&event)->state);
        break;
      // The viewer recentred from the headset's own menu: "straight ahead" has moved.
      case XR_TYPE_EVENT_DATA_REFERENCE_SPACE_CHANGE_PENDING:
        xr.recentred = true;
        break;
      case XR_TYPE_EVENT_DATA_INTERACTION_PROFILE_CHANGED:
      case XR_TYPE_EVENT_DATA_INTERACTION_RENDER_MODELS_CHANGED_EXT:
        xr.controllersChanged = true;
        break;
      default:
        break;
    }
    event = {XR_TYPE_EVENT_DATA_BUFFER};
  }
  int recentred = xr.recentred ? 4 : 0;
  xr.recentred = false;
  int changed = xr.controllersChanged ? 8 : 0;
  xr.controllersChanged = false;
  return (xr.running ? 1 : 0) | (xr.lost ? 2 : 0) | recentred | changed | (static_cast<int>(xr.state) << 8);
}

JNIEXPORT jboolean JNICALL Java_app_stormlight_xr_XrNative_beginFrame(JNIEnv* env, jclass, jfloatArray array) {
  XrFrameState frame{XR_TYPE_FRAME_STATE};
  if (failed(xrWaitFrame(xr.session, nullptr, &frame), "wait for a frame")) return false;
  // (A frame dropped by the headset is still begun, and is ended as usual.)
  if (failed(xrBeginFrame(xr.session, nullptr), "begin a frame")) return false;
  xr.time = frame.predictedDisplayTime;
  xr.shouldRender = frame.shouldRender;

  float out[FRAME_SIZE] = {};
  out[0] = xr.shouldRender ? 1 : 0;

  XrViewLocateInfo locate{XR_TYPE_VIEW_LOCATE_INFO};
  locate.viewConfigurationType = XR_VIEW_CONFIGURATION_TYPE_PRIMARY_STEREO;
  locate.displayTime = xr.time;
  locate.space = xr.local;
  XrViewState tracking{XR_TYPE_VIEW_STATE};
  uint32_t count = 0;
  xr.views[0] = {XR_TYPE_VIEW};
  xr.views[1] = {XR_TYPE_VIEW};
  xr.viewsValid = XR_SUCCEEDED(xrLocateViews(xr.session, &locate, &tracking, 2, &count, xr.views)) &&
                  (tracking.viewStateFlags & XR_VIEW_STATE_ORIENTATION_VALID_BIT);
  out[1] = xr.viewsValid ? 1 : 0;
  XrPosef pose{};
  XrPosef head{};
  const bool headValid = ::locate(xr.head, &head);
  if (headValid) {
    out[2] = 1;
    putPose(out + 3, head);
    xr.headAt = head.position;
  }
  for (int e = 0; e < 2; e++) {
    float* at = putPose(out + 10 + 11 * e, xr.views[e].pose);
    *at++ = xr.views[e].fov.angleLeft;
    *at++ = xr.views[e].fov.angleRight;
    *at++ = xr.views[e].fov.angleUp;
    *at++ = xr.views[e].fov.angleDown;
  }

  XrActiveActionSet active{xr.actions, XR_NULL_PATH};
  XrActionsSyncInfo sync{XR_TYPE_ACTIONS_SYNC_INFO};
  sync.countActiveActionSets = 1;
  sync.activeActionSets = &active;
  // Anything but plain success means another app has the controllers right now.
  bool live = xrSyncActions(xr.session, &sync) == XR_SUCCESS;
  makeTrackers();
  for (int h = 0; h < 2; h++) {
    float* at = out + 32 + 12 * h;
    XrPath hand = xr.hands[h].path;
    bool aimed = live && ::locate(xr.hands[h].aim, &pose);
    int held = 0;
    bool bare = live && readHand(h, aimed, headValid ? &head : nullptr, &pose, &held,
                                 out + 56 + 4 * XR_HAND_JOINT_COUNT_EXT * h);
    // A bare hand out of sight still "points" from where it was last seen: that isn't a controller.
    aimed = aimed && !bare && holdsController(h);
    if (aimed || bare) {
      at[0] = 1;
      putPose(at + 1, pose);
    }
    if (!bare)
      for (int b = 0; b < 5; b++)
        if (button(live, xr.buttons[b], hand) > 0) held |= 1 << b;
    at[8] = live ? static_cast<float>(held) : -1;
    const Model* model = current[h].load();
    if (aimed && ::locate(model ? model->space : xr.hands[h].grip, &pose)) {
      out[GRIPS + 8 * h] = 1;
      putPose(out + GRIPS + 8 * h + 1, pose);
    }
    for (int p = 0; p < 2; p++) {
      XrActionStateFloat pull{XR_TYPE_ACTION_STATE_FLOAT};
      XrActionStateGetInfo which = request(xr.pulls[p], hand);
      if (live && XR_SUCCEEDED(xrGetActionStateFloat(xr.session, &which, &pull)) && pull.isActive)
        out[GRIPS + 16 + 2 * h + p] = pull.currentState;
    }
    int swiped = 0;
    if (bare && xr.swipes)
      for (int t = 0; t < 5; t++)
        if (button(live, xr.thumbs[t], hand) > 0) swiped |= 1 << t;
    at[11] = bare ? static_cast<float>(1 + swiped) : 0;
    XrActionStateVector2f value{XR_TYPE_ACTION_STATE_VECTOR2F};
    XrActionStateGetInfo info = request(xr.stick, hand);
    if (live && XR_SUCCEEDED(xrGetActionStateVector2f(xr.session, &info, &value)) && value.isActive) {
      at[9] = value.currentState.x;
      at[10] = value.currentState.y;
    }
  }
  env->SetFloatArrayRegion(array, 0, FRAME_SIZE, out);
  return true;
}

// Images for each eye by itself, for when the drawing programs won't do both at once. Before the first frame.
JNIEXPORT jboolean JNICALL Java_app_stormlight_xr_XrNative_separateEyes(JNIEnv*, jclass) {
  dropEyes();
  return createEach();
}

// For the developer capture: makes the picture being drawn for the left eye the one glReadPixels reads.
JNIEXPORT void JNICALL Java_app_stormlight_xr_XrNative_readLeft(JNIEnv*, jclass, jboolean on) {
  static GLuint reader = 0;
  Eye& eye = xr.eyes[0];
  if (!xr.multiview || eye.index >= eye.textures.size()) return;
  if (on) {
    glGenFramebuffers(1, &reader);
    glBindFramebuffer(GL_FRAMEBUFFER, reader);
    glFramebufferTextureLayer(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, eye.textures[eye.index], 0, 0);
  } else {
    glBindFramebuffer(GL_FRAMEBUFFER, eye.framebuffers[eye.index]);
    glDeleteFramebuffers(1, &reader);
  }
}

// Gets the next picture of an eye (or of both, as eye 0) and returns the framebuffer that draws into it.
JNIEXPORT jint JNICALL Java_app_stormlight_xr_XrNative_acquire(JNIEnv*, jclass, jint e) {
  if (e < 0 || e > 1) return -1;
  Eye& eye = xr.eyes[e];
  uint32_t index = 0;
  if (failed(xrAcquireSwapchainImage(eye.chain, nullptr, &index), "get a display image")) return -1;
  XrSwapchainImageWaitInfo wait{XR_TYPE_SWAPCHAIN_IMAGE_WAIT_INFO};
  // Two seconds, not for ever: a headset that never hands the image over must not hold the
  // graphics thread, which the app waits for when it closes.
  wait.timeout = 2000000000LL;
  XrResult waited = xrWaitSwapchainImage(eye.chain, &wait);
  if (failed(waited, "get a display image")) return -1;
  if (waited != XR_SUCCESS || index >= eye.framebuffers.size()) {
    xr.error = "The headset didn't hand over a display image.";
    return -1;
  }
  eye.index = index;
  return static_cast<jint>(eye.framebuffers[index]);
}

JNIEXPORT void JNICALL Java_app_stormlight_xr_XrNative_release(JNIEnv*, jclass, jint e) {
  // Drop the depth, so the chip never writes it out to memory.
  const GLenum discard[] = {GL_DEPTH_ATTACHMENT};
  glInvalidateFramebuffer(GL_FRAMEBUFFER, 1, discard);
  if (e < 0 || e > 1) return;
  failed(xrReleaseSwapchainImage(xr.eyes[e].chain, nullptr), "finish a display image");
}

// The headset's own model of the controller in hand [h], as a binary glTF file, or null when it has none
// (yet). [known] holds the model the app has already, as two numbers that name it, and is brought up to date; an
// empty array says that is still the right one. Slow: not for the graphics thread.
JNIEXPORT jbyteArray JNICALL Java_app_stormlight_xr_XrNative_loadModel(JNIEnv* env, jclass, jint h, jlongArray known) {
  if (h < 0 || h > 1) return nullptr;
  jlong have[2] = {};
  env->GetLongArrayRegion(known, 0, 2, have);
  jlong now[2] = {};
  std::vector<uint8_t> bytes;
  bool found = xr.standardModels && standardModel(h, have, now, bytes);
  if (!found) {
    current[h].store(nullptr);
    found = xr.renderModels && metaModel(h, have, now, bytes);
  }
  if (!found) return nullptr;
  jbyteArray file = env->NewByteArray(static_cast<jsize>(bytes.size()));
  if (!file) return nullptr;
  env->SetByteArrayRegion(file, 0, static_cast<jsize>(bytes.size()), reinterpret_cast<const jbyte*>(bytes.data()));
  env->SetLongArrayRegion(known, 0, 2, now);
  return file;
}

// A KTX2 picture as RGBA, or null.
JNIEXPORT jbyteArray JNICALL Java_app_stormlight_xr_XrNative_readKtx(JNIEnv* env, jclass, jbyteArray file, jintArray size) {
  std::vector<uint8_t> bytes(env->GetArrayLength(file)), rgba;
  env->GetByteArrayRegion(file, 0, static_cast<jsize>(bytes.size()), reinterpret_cast<jbyte*>(bytes.data()));
  uint32_t width = 0, height = 0;
  if (!readKtx(bytes.data(), bytes.size(), rgba, width, height)) return nullptr;
  const jint both[2] = {static_cast<jint>(width), static_cast<jint>(height)};
  env->SetIntArrayRegion(size, 0, 2, both);
  jbyteArray result = env->NewByteArray(static_cast<jsize>(rgba.size()));
  if (result) env->SetByteArrayRegion(result, 0, static_cast<jsize>(rgba.size()), reinterpret_cast<const jbyte*>(rgba.data()));
  return result;
}

// The names of the parts of hand [h]'s model that the headset moves, in the order modelState gives them.
JNIEXPORT jobjectArray JNICALL Java_app_stormlight_xr_XrNative_modelParts(JNIEnv* env, jclass, jint h) {
  const Model* model = current[h].load();
  const jsize count = model ? static_cast<jsize>(model->parts.size()) : 0;
  jobjectArray names = env->NewObjectArray(count, env->FindClass("java/lang/String"), nullptr);
  for (jsize i = 0; i < count; i++) env->SetObjectArrayElement(names, i, env->NewStringUTF(model->parts[i].c_str()));
  return names;
}

// Where those parts are: for each, whether it shows and its pose (7). Returns how many there are.
JNIEXPORT jint JNICALL Java_app_stormlight_xr_XrNative_modelState(JNIEnv* env, jclass, jint h, jfloatArray out) {
  const Model* model = current[h].load();
  if (!model || model->parts.empty()) return 0;
  const size_t count = model->parts.size();
  static std::vector<XrRenderModelNodeStateEXT> states;
  static std::vector<float> values;
  states.assign(count, {});
  XrRenderModelStateGetInfoEXT info{XR_TYPE_RENDER_MODEL_STATE_GET_INFO_EXT};
  info.displayTime = xr.time;
  XrRenderModelStateEXT state{XR_TYPE_RENDER_MODEL_STATE_EXT};
  state.nodeStateCount = static_cast<uint32_t>(count);
  state.nodeStates = states.data();
  if (static_cast<size_t>(env->GetArrayLength(out)) < count * 8 || XR_FAILED(xr.modelState(model->handle, &info, &state)))
    return 0;
  values.resize(count * 8);
  for (size_t i = 0; i < count; i++) {
    values[i * 8] = states[i].isVisible ? 1 : 0;
    putPose(&values[i * 8 + 1], states[i].nodePose);
  }
  env->SetFloatArrayRegion(out, 0, static_cast<jsize>(count * 8), values.data());
  return static_cast<jint>(count);
}

// The headset's model of hand [h] as triangles in the cinema, [matrix] being the way there. Each corner
// is a position and a texture position: how near the hand's outline it is, and how far it faces down.
// Fills [out] when it has exactly the right size, and returns that size, or 0 without a model.
JNIEXPORT jint JNICALL Java_app_stormlight_xr_XrNative_handMesh(JNIEnv* env, jclass, jint h, jfloatArray matrix,
                                                              jfloatArray out) {
  const Hand& hand = xr.hands[h];
  const jint size = static_cast<jint>(hand.corners.size() * 5);
  if (size == 0 || env->GetArrayLength(out) != size) return size;
  float m[16];
  env->GetFloatArrayRegion(matrix, 0, 16, m);
  static std::vector<float> each, all;
  each.resize(hand.points.size() * 5);
  all.resize(size);
  for (size_t v = 0; v < hand.points.size(); v++) {
    XrVector3f p{0, 0, 0}, n{0, 0, 0};
    const int16_t of[4] = {hand.jointsOf[v].x, hand.jointsOf[v].y, hand.jointsOf[v].z, hand.jointsOf[v].w};
    const float weight[4] = {hand.weights[v].x, hand.weights[v].y, hand.weights[v].z, hand.weights[v].w};
    float sum = 0;
    for (int i = 0; i < 4; i++) {
      if (weight[i] <= 0 || of[i] < 0 || static_cast<size_t>(of[i]) >= hand.bind.size()) continue;
      const XrPosef& bind = hand.bind[of[i]];
      const XrPosef& now = hand.joints[of[i]];
      const XrQuaternionf back = {-bind.orientation.x, -bind.orientation.y, -bind.orientation.z, bind.orientation.w};
      XrVector3f at = turned(back, hand.points[v] - bind.position);
      at = turned(now.orientation, {at.x * hand.size, at.y * hand.size, at.z * hand.size});
      const XrVector3f way = turned(now.orientation, turned(back, hand.normals[v]));
      p = {p.x + weight[i] * (at.x + now.position.x), p.y + weight[i] * (at.y + now.position.y),
           p.z + weight[i] * (at.z + now.position.z)};
      n = {n.x + weight[i] * way.x, n.y + weight[i] * way.y, n.z + weight[i] * way.z};
      sum += weight[i];
    }
    if (sum > 0) p = {p.x / sum, p.y / sum, p.z / sum};
    const float around = std::max(length(n), 1e-5f);
    XrVector3f look = xr.headAt - p;
    const float far = std::max(length(look), 1e-5f);
    float* corner = &each[v * 5];
    corner[0] = m[0] * p.x + m[4] * p.y + m[8] * p.z + m[12];
    corner[1] = m[1] * p.x + m[5] * p.y + m[9] * p.z + m[13];
    corner[2] = -(m[2] * p.x + m[6] * p.y + m[10] * p.z + m[14]);  // The app's z points the other way.
    corner[3] = 1 - std::min(std::fabs(n.x * look.x + n.y * look.y + n.z * look.z) / (around * far), 1.0f);
    corner[4] = 0.5f - 0.5f * n.y / around;
  }
  for (size_t i = 0; i < hand.corners.size(); i++) memcpy(&all[i * 5], &each[hand.corners[i] * 5], 5 * sizeof(float));
  env->SetFloatArrayRegion(out, 0, size, all.data());
  return size;
}

// Whether the film's own layer has a picture of this size to go on showing.
JNIEXPORT jboolean JNICALL Java_app_stormlight_xr_XrNative_filmReady(JNIEnv*, jclass, jint width, jint height) {
  const Film& film = xr.film;
  return !film.refused && film.ready && film.width == width && film.height == height;
}

// A framebuffer to draw the film's newest picture into for its own layer, bottom row first; filmEnd
// follows. 0 when the layer keeps the picture it has, and -1 when it can't show the film: it is then
// drawn in the scene instead.
JNIEXPORT jint JNICALL Java_app_stormlight_xr_XrNative_filmBegin(JNIEnv*, jclass, jint width, jint height) {
  Film& film = xr.film;
  if (film.refused || width < 1 || height < 1 || width > film.maxWidth || height > film.maxHeight) return -1;
  if (film.chain == XR_NULL_HANDLE || film.width != width || film.height != height) {
    if (!makeFilm(width, height)) {
      LOG("The film's own layer was refused; drawing it in the scene.");
      dropFilm();
      film.refused = true;
      return -1;
    }
  }
  uint32_t index = 0;
  if (XR_FAILED(xrAcquireSwapchainImage(film.chain, nullptr, &index))) return film.ready ? 0 : -1;
  XrSwapchainImageWaitInfo wait{XR_TYPE_SWAPCHAIN_IMAGE_WAIT_INFO};
  wait.timeout = 2000000000LL;
  if (xrWaitSwapchainImage(film.chain, &wait) != XR_SUCCESS || index >= film.framebuffers.size()) {
    film.refused = true;
    return -1;
  }
  film.index = index;
  return static_cast<jint>(film.framebuffers[index]);
}

// The picture is drawn: hands it to the headset. False when the layer can't show it.
JNIEXPORT jboolean JNICALL Java_app_stormlight_xr_XrNative_filmEnd(JNIEnv*, jclass) {
  Film& film = xr.film;
  glBindFramebuffer(GL_FRAMEBUFFER, 0);
  if (film.levels > 1) {
    glBindTexture(GL_TEXTURE_2D, film.textures[film.index]);
    glGenerateMipmap(GL_TEXTURE_2D);
    glBindTexture(GL_TEXTURE_2D, 0);
  }
  film.ready = XR_SUCCEEDED(xrReleaseSwapchainImage(film.chain, nullptr));
  return film.ready;
}

// [drawn] says whether both eyes were drawn this frame; [room] shows the real room behind them.
// [screen], when the film is on its own layer this frame: its pose (7), width, height, radius (0
// when flat), and how two eyes share the picture (0 one for both, 1 side by side, 2 over under).
JNIEXPORT jboolean JNICALL Java_app_stormlight_xr_XrNative_endFrame(JNIEnv* env, jclass, jboolean drawn, jboolean room,
                                                                  jfloatArray screen) {
  XrCompositionLayerProjectionView views[2] = {{XR_TYPE_COMPOSITION_LAYER_PROJECTION_VIEW},
                                               {XR_TYPE_COMPOSITION_LAYER_PROJECTION_VIEW}};
  XrCompositionLayerProjection layer{XR_TYPE_COMPOSITION_LAYER_PROJECTION};
  const XrCompositionLayerBaseHeader* layers[3] = {};
  XrCompositionLayerSettingsFB fine{XR_TYPE_COMPOSITION_LAYER_SETTINGS_FB};
  fine.layerFlags = XR_COMPOSITION_LAYER_SETTINGS_QUALITY_SUPER_SAMPLING_BIT_FB;
  XrCompositionLayerQuad quads[2] = {{XR_TYPE_COMPOSITION_LAYER_QUAD}, {XR_TYPE_COMPOSITION_LAYER_QUAD}};
  XrCompositionLayerCylinderKHR curves[2] = {{XR_TYPE_COMPOSITION_LAYER_CYLINDER_KHR},
                                             {XR_TYPE_COMPOSITION_LAYER_CYLINDER_KHR}};
  uint32_t count = 0;
  if (screen && drawn && xr.film.ready) {
    // Behind the scene, which has a hole where the screen is: whatever is in front stays in front.
    float at[11];
    env->GetFloatArrayRegion(screen, 0, 11, at);
    XrPosef pose = {{at[3], at[4], at[5], at[6]}, {at[0], at[1], at[2]}};
    const int split = static_cast<int>(at[10]);
    const Film& film = xr.film;
    for (int e = 0; e < (split == 0 ? 1 : 2); e++) {
      XrSwapchainSubImage part{film.chain, {{0, 0}, {film.width, film.height}}, 0};
      if (split == 1) part.imageRect = {{e * (film.width / 2), 0}, {film.width / 2, film.height}};
      // The left eye has the top half, which is the far end of a picture that starts at the bottom.
      if (split == 2) part.imageRect = {{0, (1 - e) * (film.height / 2)}, {film.width, film.height / 2}};
      XrEyeVisibility eyes = split == 0 ? XR_EYE_VISIBILITY_BOTH : e == 0 ? XR_EYE_VISIBILITY_LEFT : XR_EYE_VISIBILITY_RIGHT;
      const void* next = film.settings ? &fine : nullptr;
      if (at[9] > 0) {
        curves[e].next = next;
        curves[e].space = xr.local;
        curves[e].eyeVisibility = eyes;
        curves[e].subImage = part;
        curves[e].pose = pose;
        curves[e].radius = at[9];
        curves[e].centralAngle = at[7] / at[9];
        curves[e].aspectRatio = at[7] / at[8];
        layers[count++] = reinterpret_cast<XrCompositionLayerBaseHeader*>(&curves[e]);
      } else {
        quads[e].next = next;
        quads[e].space = xr.local;
        quads[e].eyeVisibility = eyes;
        quads[e].subImage = part;
        quads[e].pose = pose;
        quads[e].size = {at[7], at[8]};
        layers[count++] = reinterpret_cast<XrCompositionLayerBaseHeader*>(&quads[e]);
      }
    }
    layer.layerFlags = XR_COMPOSITION_LAYER_BLEND_TEXTURE_SOURCE_ALPHA_BIT;
  }
  const uint32_t films = count;
  XrFrameEndInfo end{XR_TYPE_FRAME_END_INFO};
  end.displayTime = xr.time;
  end.environmentBlendMode = xr.blend;
  if (drawn && xr.shouldRender && xr.viewsValid) {
    for (int e = 0; e < 2; e++) {
      views[e].pose = xr.views[e].pose;
      views[e].fov = xr.views[e].fov;
      views[e].subImage.swapchain = xr.eyes[xr.multiview ? 0 : e].chain;
      views[e].subImage.imageArrayIndex = xr.multiview ? e : 0;
      views[e].subImage.imageRect.extent = {xr.eyes[e].width, xr.eyes[e].height};
    }
    layer.space = xr.local;
    layer.viewCount = 2;
    layer.views = views;
    if (room && xr.passthrough) {
      end.environmentBlendMode = XR_ENVIRONMENT_BLEND_MODE_ALPHA_BLEND;
      layer.layerFlags = XR_COMPOSITION_LAYER_BLEND_TEXTURE_SOURCE_ALPHA_BIT;
    }
    layers[count++] = reinterpret_cast<XrCompositionLayerBaseHeader*>(&layer);
    end.layerCount = count;
    end.layers = layers;
  }
  if (films > 0 && end.layerCount > films) {
    XrResult result = xrEndFrame(xr.session, &end);
    if (XR_SUCCEEDED(result)) return true;
    // Not on this headset: the film is drawn in the scene from the next frame on.
    LOG("The film's own layer was refused (%d); drawing it in the scene.", result);
    xr.film.refused = true;
    end.layerCount = 1;
    end.layers = layers + films;
  }
  return !failed(xrEndFrame(xr.session, &end), "show a frame");
}

JNIEXPORT jstring JNICALL Java_app_stormlight_xr_XrNative_error(JNIEnv* env, jclass) {
  return env->NewStringUTF(xr.error.c_str());
}

JNIEXPORT void JNICALL Java_app_stormlight_xr_XrNative_destroy(JNIEnv* env, jclass) {
  dropEyes();
  dropFilm();
  auto drop = xr.instance ? function<PFN_xrDestroyHandTrackerEXT>("xrDestroyHandTrackerEXT") : nullptr;
  for (auto& hand : xr.hands)
    if (hand.tracker != XR_NULL_HANDLE && drop) drop(hand.tracker);
  if (xr.session) xrDestroySession(xr.session);
  if (xr.instance) xrDestroyInstance(xr.instance);
  if (xr.display != EGL_NO_DISPLAY) {
    eglMakeCurrent(xr.display, EGL_NO_SURFACE, EGL_NO_SURFACE, EGL_NO_CONTEXT);
    if (xr.surface != EGL_NO_SURFACE) eglDestroySurface(xr.display, xr.surface);
    if (xr.context != EGL_NO_CONTEXT) eglDestroyContext(xr.display, xr.context);
    eglTerminate(xr.display);
  }
  if (xr.activity) env->DeleteGlobalRef(xr.activity);
  for (auto& one : current) one.store(nullptr);
  models.clear();
  xr = State();
}

}  // extern "C"
