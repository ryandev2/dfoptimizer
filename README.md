<p align="center">
  <img src="https://raw.githubusercontent.com/ryandev2/dfoptimizer/main/mod/src/main/resources/assets/dfoptimizer/icon.png" width="128" height="128" alt="DFOptimizer icon">
</p>

<h1 align="center">DFOptimizer</h1>

<p align="center">Client-side FPS boost for <a href="https://mcdiamondfire.com">DiamondFire</a>.</p>

<p align="center">
  <img src="https://raw.githubusercontent.com/ryandev2/dfoptimizer/main/docs/before-after.jpg" alt="The same codespace without and with DFOptimizer: neighbouring plots hidden, higher FPS">
</p>

DFOptimizer makes large DiamondFire codespaces cheaper to render and keeps the view focused on your plot.
It supports floating plots in DiamondFire 9.0, where a plot can load on a different node or at new coordinates.

## Features

### Fast code chests

Every parameter chest in a codespace is normally a block entity, re-rendered every frame. A large codespace has
thousands of them. DFOptimizer bakes code chests into the world mesh as a static model, so they cost almost
nothing to draw. Chests anywhere else stay vanilla.

### Code sign text distance

Sign text is the most expensive thing in a codespace. DFOptimizer only draws the text of code signs within a
set distance (32 blocks by default). The signs themselves stay, and up close you can read everything as usual.
Code chests and code signs also stop ticking on your client, since there is nothing to animate.

### Plot filter

Only the plot you are on is rendered:

- **Anything outside your plot** is filtered when its bounds are known, including terrain, signs, chests,
  entities and particles from neighbouring plots if they're loaded.
- **Your own codespace** only shows in dev mode.
- **At spawn** nothing is hidden.

When DFOptimizer isn't sure where your plot is, it hides nothing.

### Plot detection

- **With [CodeClient](https://modrinth.com/mod/codeclient)**, its live plot info is used.
- **Without CodeClient**, DFOptimizer recognises the codespace next to your plot. In play and build mode it can
  also recognise floating plots from the generated ground at their east edge, even when the codespace is
  outside the loaded chunks.
- **With floating plots**, detection uses the current location. Confirmed bounds carry over when you switch
  between dev, build and play during the same visit. The filter leaves everything visible until the relevant chunks
  load or plot information is available.

## Settings

Open DFOptimizer in [Mod Menu](https://modrinth.com/mod/modmenu), or use:

- `/dfoptimizer` shows the status;
- `/dfoptimizer chests on|off` switches fast code chests;
- `/dfoptimizer plotfilter on|off` switches the plot filter;
- `/dfoptimizer signtext <blocks>` sets the code sign text distance (`0` = always draw).

## Compatibility

- **Requires:** Minecraft 26.3, Fabric Loader, Fabric API.
- **Works with:** Sodium (recommended), Iris, CodeClient and Mod Menu.
- **Without Sodium:** also works.

## Disclaimer

DFOptimizer is purely visual. It only changes what your own client draws, sends nothing to the server, automates
nothing and does nothing outside DiamondFire. It is not affiliated with DiamondFire.

## License

[MIT](LICENSE)
